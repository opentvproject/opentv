/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The way from the guide on disk to the Sports page. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SportsGuideTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = AppSettings.get(context)
    private val now = 1_798_056_000_000L
    private val queries = CopyOnWriteArrayList<String>()
    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private val catalog get() = app.repository
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> queries += sql }, Runnable::run).build()
        app = TestCatalog(db, settings)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        settings.sportsGuideMark = ""
        settings.sportsUntilMillis = 0
        db.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = "http://example.test/1"))
        db.categories().upsertAll(listOf(category("s", "Sport"), category("f", "Films")))
        db.channels().upsertAll(listOf(harbour, bay, films))
    }

    @After
    fun tearDown() {
        scope.cancel()
        app.close()
        db.close()
        settings.setLiveEnabled(true)
        settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        settings.setCategoriesOff(settings.offCategories.value, off = false)
        settings.setChannelsLocked(listOf(harbour, bay, films), locked = false)
        settings.clearPin()
        settings.epgOffsets.value.keys.forEach { settings.setEpgOffset(it, 0) }
        settings.sportsGuideMark = ""
        settings.sportsUntilMillis = 0
    }

    private val harbour = channel(1, "Harbour Sport", "s", "harbour")
    private val bay = channel(2, "Bay Sport", "s", "bay")
    private val films = channel(3, "Films One", "f", "films")

    private fun category(id: String, name: String) = Category(id = id, sourceId = 1, name = name, kind = StreamKind.LIVE)

    private fun channel(id: Long, name: String, category: String, guide: String?) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, groupKey = name.lowercase().filter { it != ' ' }, categoryId = category,
        logoUrl = null, epgChannelId = guide, number = null, streamUrl = "http://example.test/$id", sortIndex = id.toInt(),
    )

    /** [from] and [to] in minutes from now. */
    private fun programme(guide: String, title: String, from: Int, to: Int, category: String? = "Sport", feed: Long = 1, about: String? = null) =
        Programme(
            feedId = feed, epgChannelId = guide, startUtcMillis = now + from * 60_000L, endUtcMillis = now + to * 60_000L, title = title,
            category = category, description = about,
        )

    private suspend fun guide(vararg programmes: Programme) = db.programmes().upsertAll(programmes.toList())

    private fun sports(settledMillis: Long = 50) =
        SportsGuide(db.programmes(), db.channels(), catalog, settings, scope, clock = { now }, settledMillis = settledMillis)

    private suspend fun read(): List<SportEvent> = withTimeout(60_000) { sports().schedule.first { it?.complete == true }!!.events }

    private suspend fun titles() = read().map { it.title }

    /** What a first start with this guide finds out. */
    private suspend fun hasEntry(): Boolean = withTimeout(20_000) {
        settings.sportsGuideMark = ""
        settings.sportsUntilMillis = 0
        val sports = sports()
        val watching = scope.launch { sports.offered.collect { } }
        while (settings.sportsGuideMark.isEmpty()) delay(5)
        watching.cancel()
        settings.sportsUntilMillis > now
    }

    @Test
    fun `an empty sports schedule reads only the near days and one remaining range`() = runBlocking<Unit> {
        guide(programme("harbour", "Evening news", 0, 90, category = "News"))
        queries.clear()
        withTimeout(20_000) {
            assertThat(sports().schedule.first { it?.complete == true }!!.events).isEmpty()
        }
        assertThat(queries.count { "category NOT IN" in it }).isAtMost(2)
    }

    /** Whether the guide itself has been read, and not only asked whether it has changed. */
    private fun guideWasRead() = queries.any { "category NOT IN" in it }

    // ---- What counts, and when --------------------------------------------------------------------

    @Test
    fun `sport by its category or by its title, from now on`() = runBlocking<Unit> {
        guide(
            programme("harbour", "Over already", -120, -10),
            programme("harbour", "Northport v Southbay", -30, 90),
            programme("harbour", "Tennis: Shoreline Open", 90, 200, category = null),
            programme("harbour", "Cooking on the Quay", 200, 230, category = null),
            programme("harbour", "Golf: The Links Cup", 230, 300, category = "Undefined"),
            programme("harbour", "No information", 300, 330),
            programme("bay", "Boxing Day Special", 0, 60, category = null),
            programme("bay", "Sunday Social", 60, 120, category = "Deportes"),
            programme("films", "Goal!", 0, 120, category = "Movie"),
            programme("films", "Live Football: The Musical", 120, 240, category = "Film"),
            programme("nobody", "Rugby: Cape v Bay", 0, 120),
            programme("harbour", "A mistake", 60 * 24 * 400, 60 * 24 * 400 + 60),
        )
        assertThat(titles()).containsExactly("Northport v Southbay", "Tennis: Shoreline Open", "Golf: The Links Cup", "Sunday Social")
        assertThat(read().first { it.title.startsWith("Tennis") }.sport).isEqualTo(Sport.TENNIS)
    }

    @Test
    fun `what two guides have at the same time counts once`() = runBlocking<Unit> {
        val mine = db.epgFeeds().insert(EpgFeed(name = "Mine", url = "http://example.test/mine"))
        val free = db.epgFeeds().insert(EpgFeed(name = "Free", url = "http://example.test/free", builtIn = true))
        guide(
            programme("harbour", "Northport v Southbay", 0, 120, feed = mine),
            programme("harbour", "Cooking on the Quay", 120, 180, category = null, feed = mine),
            programme("harbour", "Northport v Southbay", 5, 120, feed = free),
            // An hour out, or the viewer's own guide is: in Live TV it is cooking at that time.
            programme("harbour", "Tennis: Shoreline Open", 120, 180, feed = free),
            programme("harbour", "Golf: The Links Cup", 130, 170, category = null, feed = free),
            programme("harbour", "Rugby: Cape v Bay", 180, 280, feed = free),
        )
        assertThat(read().map { it.title to it.showings.size }).containsExactly("Northport v Southbay" to 1, "Rugby: Cape v Bay" to 1)
    }

    @Test
    fun `a guide correction moves the times and what is still on`() = runBlocking<Unit> {
        guide(
            programme("harbour", "Northport v Southbay", -90, -10),
            programme("bay", "Rugby: Cape v Bay", 10, 30),
            programme("bay", "Darts Masters", 100, 160),
        )
        assertThat(titles()).containsExactly("Rugby: Cape v Bay", "Darts Masters")
        // The first guide is an hour late, the second an hour early.
        settings.setEpgOffset("harbour", 60)
        settings.setEpgOffset("bay", -60)
        val events = read().associateBy { it.title }
        assertThat(events.keys).containsExactly("Northport v Southbay", "Darts Masters")
        assertThat(events.getValue("Northport v Southbay").startMillis).isEqualTo(now - 30 * 60_000L)
        assertThat(events.getValue("Darts Masters").startMillis).isEqualTo(now + 40 * 60_000L)
    }

    @Test
    fun `one match in two guides on three channels is one row`() = runBlocking<Unit> {
        db.channels().upsertAll(
            listOf(
                // The best copy has no guide of its own.
                channel(4, "Harbour Sport", "s", null).copy(qualityRank = 400, qualityLabel = "4K"),
                channel(5, "Coast Sport", "s", "nothing-there").copy(matchedEpgId = "bay"),
            ),
        )
        guide(
            programme("harbour", "Live Football", -30, 90, about = "Northport v Southbay from the Harbour Stadium."),
            programme("bay", "Premier League: Southbay vs Northport", 0, 90, category = "Football"),
            // The same channel out of a second guide.
            programme("bay", "Premier League: Southbay vs Northport", 0, 90, category = "Football", feed = 2),
        )
        val event = read().single()
        assertThat(event.showings.map { it.name }).containsExactly("Harbour Sport", "Bay Sport", "Coast Sport").inOrder()
        assertThat(event.showings.first().channel.id).isEqualTo(4)
        assertThat(event.showings.first().copies.map { it.id }).containsExactly(4L, 1L).inOrder()
        assertThat(event.sport).isEqualTo(Sport.FOOTBALL)
        assertThat(event.about).startsWith("Northport v Southbay")

        settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL)
        assertThat(read().single().showings.map { it.channel.id }).containsExactly(1L, 2L, 5L)
    }

    // ---- What must not be there -------------------------------------------------------------------

    @Test
    fun `hidden channels, stations and switched-off providers stay out`() = runBlocking<Unit> {
        guide(programme("harbour", "Northport v Southbay", 0, 90), programme("bay", "Rugby: Cape v Bay", 0, 90))
        db.channels().upsertAll(listOf(harbour.copy(hidden = true), bay.copy(radio = true)))
        assertThat(titles()).isEmpty()
        db.channels().upsertAll(listOf(harbour, bay))
        assertThat(titles()).hasSize(2)
        db.sources().update(db.sources().enabled().single().copy(enabled = false))
        assertThat(titles()).isEmpty()
    }

    @Test
    fun `a guide that is switched off stays out, also while the page is open`() = runBlocking<Unit> {
        val feeds = db.epgFeeds()
        val off = feeds.insert(EpgFeed(name = "Second", url = "http://example.test/g"))
        guide(
            programme("harbour", "Northport v Southbay", 0, 90, feed = off + 1),
            programme("bay", "Rugby: Cape v Bay", 0, 90, feed = off),
            programme("bay", "Darts Masters", 90, 180, category = null, feed = off),
        )
        val sports = sports()
        withTimeout(20_000) {
            assertThat(sports.schedule.first { it?.complete == true }!!.events).hasSize(3)
            feeds.setEnabled(off, false)
            assertThat(sports.schedule.first { it!!.events.size == 1 }!!.events.single().title).isEqualTo("Northport v Southbay")
            feeds.setEnabled(off, true)
            assertThat(sports.schedule.first { it!!.events.size == 3 }).isNotNull()
        }
    }

    @Test
    fun `switched-off categories and locked channels stay out`() = runBlocking<Unit> {
        guide(programme("harbour", "Northport v Southbay", 0, 90), programme("films", "Rugby: Cape v Bay", 0, 90))
        settings.setCategoriesOff(listOf(AppSettings.categoryKey(1, "f")), off = true)
        assertThat(titles()).containsExactly("Northport v Southbay")
        settings.setChannelsLocked(listOf(harbour), locked = true)
        // Without a PIN a lock is only a note to self.
        assertThat(titles()).containsExactly("Northport v Southbay")
        settings.setPin("4711")
        assertThat(titles()).isEmpty()
    }

    @Test
    fun `what is locked while the page is open goes at once`() = runBlocking<Unit> {
        guide(programme("harbour", "Northport v Southbay", 0, 90), programme("bay", "Rugby: Cape v Bay", 0, 90))
        // So long that the guide can't have been read again.
        val sports = sports(settledMillis = 60_000)
        withTimeout(20_000) {
            assertThat(sports.schedule.first { it != null }!!.events).hasSize(2)
            settings.setPin("4711")
            settings.setChannelsLocked(listOf(harbour), locked = true)
            assertThat(sports.schedule.first { it!!.events.size == 1 }!!.events.single().title).isEqualTo("Rugby: Cape v Bay")
        }
    }

    // ---- When the guide is read --------------------------------------------------------------------

    @Test
    fun `the entry is there while there is sport and the guide is only read to find out once`() = runBlocking<Unit> {
        withTimeout(20_000) {
            guide(programme("harbour", "Northport v Southbay", 0, 90))
            val first = sports()
            assertThat(first.offered.value).isFalse()
            assertThat(first.offered.first { it }).isTrue()
            assertWithMessage("read for the page").that(first.schedule.value).isNull()
            assertThat(guideWasRead()).isTrue()
            assertThat(settings.sportsUntilMillis).isEqualTo(now + 90 * 60_000L)

            // The next start with the same guide.
            queries.clear()
            val second = sports()
            assertThat(second.offered.value).isTrue()
            val watching = scope.launch { second.offered.collect { } }
            delay(400)
            assertThat(second.offered.value).isTrue()
            assertWithMessage("read again").that(guideWasRead()).isFalse()

            // A new guide without any.
            db.programmes().deleteForFeed(1)
            guide(programme("films", "Goal!", 0, 90, category = "Movie"))
            assertThat(second.offered.first { !it }).isFalse()
            assertThat(guideWasRead()).isTrue()
            watching.cancel()

            queries.clear()
            val third = sports()
            val watchingNone = scope.launch { third.offered.collect { } }
            delay(400)
            assertThat(third.offered.value).isFalse()
            assertWithMessage("empty guide read again").that(guideWasRead()).isFalse()
            watchingNone.cancel()
        }
    }

    @Test
    fun `once the sport that was found is over, the same guide is searched for more, and at once`() = runBlocking<Unit> {
        guide(programme("harbour", "Northport v Southbay", 0, 90))
        assertThat(hasEntry()).isTrue()
        settings.sportsUntilMillis = now - 1
        withTimeout(20_000) {
            val next = sports(settledMillis = 60_000)
            assertThat(next.offered.value).isFalse()
            assertThat(next.offered.first { it }).isTrue()
        }
        assertThat(settings.sportsUntilMillis).isEqualTo(now + 90 * 60_000L)
    }

    @Test
    fun `a channel goes by the first of its guides that has anything on, and so do the page and its entry`() = runBlocking<Unit> {
        db.channels().upsertAll(listOf(channel(6, "Coast", "s", "coast").copy(matchedEpgId = "other")))
        guide(programme("coast", "The News", -60, -30, category = "News"), programme("other", "Northport v Southbay", 0, 90))
        assertThat(titles()).containsExactly("Northport v Southbay")
        assertThat(hasEntry()).isTrue()
        // That guide is an hour early, so the news is still on.
        settings.setEpgOffset("coast", 60)
        assertThat(titles()).isEmpty()
        assertThat(hasEntry()).isFalse()
    }

    @Test
    fun `with Live TV switched off there is no Sports`() = runBlocking<Unit> {
        guide(programme("harbour", "Northport v Southbay", 0, 90))
        settings.sportsUntilMillis = now + 1
        settings.setLiveEnabled(false)
        withTimeout(20_000) {
            val sports = sports()
            assertThat(sports.offered.value).isFalse()
            assertThat(sports.schedule.first { it != null }!!.events).isEmpty()
            settings.setLiveEnabled(true)
            assertThat(sports.schedule.first { it!!.events.isNotEmpty() }!!.events).hasSize(1)
        }
    }

    @Test
    fun `the page follows a new guide once it has settled`() = runBlocking<Unit> {
        guide(programme("harbour", "Northport v Southbay", 0, 90))
        withTimeout(20_000) {
            val sports = sports()
            val watching = scope.launch { sports.schedule.collect { } }
            assertThat(sports.schedule.first { it != null }!!.events).hasSize(1)
            guide(programme("bay", "Rugby: Cape v Bay", 0, 90))
            assertThat(sports.schedule.first { it!!.events.size == 2 }!!.events).hasSize(2)
            watching.cancel()
        }
    }

    // ---- A big one ----------------------------------------------------------------------------------

    @Test
    fun `half a million programmes on twenty thousand channels`() = runBlocking<Unit> {
        val disk = db.openHelper.writableDatabase
        disk.execSQL(
            """
            WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM n WHERE i < 499999)
            INSERT INTO programmes (feedId, epgChannelId, startUtcMillis, endUtcMillis, title, description, category, syncStamp)
            SELECT 1, 'guide' || (i / 100), $now + (i % 100 - 10) * 5400000, $now + (i % 100 - 9) * 5400000,
                CASE i % 13 WHEN 0 THEN 'Live Football: Team ' || i || ' v Team ' || (i + 1) ELSE 'Something else ' || i END,
                'A made-up description, about as long as they are in a guide that takes the trouble to have any. Number ' || i,
                CASE i % 13 WHEN 0 THEN 'Sports' WHEN 1 THEN 'News' WHEN 2 THEN NULL WHEN 3 THEN 'Kids' ELSE 'Series ' || (i % 13) END, 1
            FROM n
            """,
        )
        disk.execSQL(
            """
            WITH RECURSIVE n(i) AS (SELECT 100 UNION ALL SELECT i + 1 FROM n WHERE i < 20099)
            INSERT INTO channels (id, sourceId, streamId, name, displayName, groupKey, qualityRank, qualityLabel, categoryId, epgChannelId,
                streamUrl, favourite, hidden, sortIndex, lastSeenMillis)
            SELECT i, 1, i, 'Channel ' || i, 'Channel ' || i, 'channel' || (i / 2), i % 2, '', 's', 'guide' || (i / 4),
                'http://example.test/' || i, 0, 0, i, 0 FROM n
            """,
        )
        queries.clear()
        val sports = sports()
        var near = 0
        var events = emptyList<SportEvent>()
        val soon = measureTimeMillis { near = sports.schedule.first { it != null }!!.events.size }
        val millis = soon + measureTimeMillis { events = sports.schedule.first { it?.complete == true }!!.events }
        println("$near events in $soon ms, all ${events.size} in $millis ms, ${queries.size} queries")

        // Today and tomorrow come first.
        assertThat(near).isIn(1 until events.size)

        // As much as anyone will scroll through, and the soonest of it.
        assertThat(events.sumOf { it.showings.size }).isAtMost(3 * SportsGuide.MOST_AIRINGS)
        assertThat(events.size).isAtLeast(SportsGuide.MOST_AIRINGS / 2)
        assertThat(events.minOf { it.endMillis }).isGreaterThan(now)
        // A second or so here. This only catches it going wrong altogether.
        assertThat(millis).isLessThan(30_000)

        // Every part is found by its place in the file, not through an index that leads all over it.
        val reading = queries.filter { "id >= ?" in it }.distinctBy { it.substringBefore("IN (") }
        assertThat(reading).hasSize(2)
        for (sql in reading) {
            disk.query("EXPLAIN QUERY PLAN " + sql.replace("?", "1")).use { plan ->
                val steps = buildList { while (plan.moveToNext()) add(plan.getString(plan.getColumnIndexOrThrow("detail"))) }
                assertWithMessage(sql).that(steps.any { "programmes USING INTEGER PRIMARY KEY" in it }).isTrue()
            }
        }

        // The entry only needs to know that there is any.
        queries.clear()
        assertThat(hasEntry()).isTrue()
        assertThat(queries.count { "category NOT IN" in it }).isEqualTo(1)
    }
}
