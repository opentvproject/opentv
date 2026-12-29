/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_MENU
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.player.PlaybackQueue
import app.opentv.radio.FakeStation
import app.opentv.testing.AppDriver
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Sports page in the real app: what somebody does with a remote, or a finger, and where it leads. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SportsScreensTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val server = FakeStation()
    private val modeAsBefore = settings.appMode.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        FakeStation.addDecoder()
        settings.lastChannelId = 0
        // As if the guide had been looked through before.
        settings.sportsUntilMillis = START + 3 * DAY
        PlaybackQueue.items = emptyList()
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        database.categories().upsertAll(
            listOf(Category("b", 1, "Bulletins", StreamKind.LIVE), Category("s", 1, "Stadium channels", StreamKind.LIVE)),
        )
        database.channels().upsertAll(
            listOf(channel(1, "News One", "b"), channel(2, "News Two", "b")) + (11L..16L).map { channel(it, "Arena $it", "s") },
        )
        database.programmes().upsertAll(
            listOf(
                programme(1, -30, 60, "The News", "News"),
                programme(11, -40, 80, "Northport v Southbay", "Football"),
                programme(12, -30, 80, "Northport v Southbay", "Football"),
                programme(13, -20, 60, "Shoreline Open Tennis", "Tennis"),
                programme(14, -10, 60, "Classic Matches", "Football highlights"),
                programme(15, 2 * DAY_MINUTES, 2 * DAY_MINUTES + 120, "Gulls v Terns", "Basketball"),
                programme(16, 2 * DAY_MINUTES + 10, 2 * DAY_MINUTES + 120, "Gulls v Terns", "Basketball"),
            ),
        )
    }

    @After
    fun tearDown() {
        try {
            driver?.close()
            server.close()
            settings.setAppMode(modeAsBefore)
            settings.setChannelsLocked(runBlocking(Dispatchers.IO) { graph.database.channels().byIds(listOf(11, 12)) }, locked = false)
            settings.clearPin()
            settings.setCategoriesOff(settings.offCategories.value, off = false)
            settings.lastChannelId = 0
            settings.sportsUntilMillis = 0
            PlaybackQueue.items = emptyList()
            runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
            assertWithMessage("streams open at once").that(server.mostOpen.get()).isAtMost(1)
        } finally {
            ServiceLocator.resetForTests()
        }
    }

    private fun channel(id: Long, name: String, category: String) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = category, logoUrl = null,
        epgChannelId = "g$id", number = id.toInt(), streamUrl = "${server.url}/$id", sortIndex = id.toInt(),
    )

    private fun programme(channel: Long, from: Int, until: Int, title: String, category: String) = Programme(
        feedId = 1, epgChannelId = "g$channel", startUtcMillis = START + from * MINUTE, endUtcMillis = START + until * MINUTE,
        title = title, category = category,
    )

    /** From the first screen to the page, with the remote on its first line. */
    private fun openPageOnTelevision() {
        settings.setAppMode(AppSettings.AppMode.TV)
        driver = AppDriver(remote = true)
        // The guide's preview is there and gone again before anything else is played, as it is for a viewer.
        app.waitFor("the guide, and its preview") { "News One" in app.focused && shows("Sports") && server.open.get() == 1 }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.reach("Sports", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page, and the connection back") {
            shows("On now") && shows("Shoreline Open Tennis") && server.open.get() == 0
        }
        app.press(KEYCODE_DPAD_RIGHT)
        app.waitFor("the first line") { "Shoreline Open Tennis" in app.focused }
    }

    private fun shows(what: String) = app.words.any { what in it }

    /** Out of the player, which spends a press or two on what it has on screen itself. */
    private fun leavePlayer() {
        repeat(3) { if (!shows("On now")) app.press(KEYCODE_BACK) }
        app.waitFor("the page") { shows("On now") }
    }

    /** What is on the page, by title, from top to bottom. */
    private fun lines(): List<String> = app.words.mapNotNull { words -> EVENTS.firstOrNull { it in words } }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `on a television, from the rail to a match and back to its line, and then to the guide`() {
        openPageOnTelevision()
        // The latest to begin first, highlights last, and one line for a match on two channels.
        assertThat(lines()).containsExactly(
            "Shoreline Open Tennis", "Northport v Southbay", "Classic Matches", "Gulls v Terns",
        ).inOrder()
        assertThat(app.words.single { "Northport v Southbay" in it }).contains("Football | Arena 11 | Arena 12")
        assertThat(app.words).containsAtLeast("On now", "Highlights and repeats").inOrder()

        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the player") { !shows("On now") && shows("Arena 13") }
        // The player steps through what is on now.
        assertThat(PlaybackQueue.items.map { it.id }).containsExactly(13L, 11L, 14L).inOrder()
        assertThat(settings.lastChannelId).isEqualTo(13)

        leavePlayer()
        app.waitFor("the line it was opened from") { "Shoreline Open Tennis" in app.focused }
        app.press(KEYCODE_BACK)
        app.waitFor("the guide, on the category it was left on") { !shows("On now") && "News One" in app.focused }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo("Sports")
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a match on two channels asks which, and the best is one more press away`() {
        openPageOnTelevision()
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("Northport v Southbay")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the question") { shows("Watch on") && app.focused == "Arena 11" }
        // Back is one step: to the page, not to the guide.
        app.press(KEYCODE_BACK)
        assertThat(shows("Watch on")).isFalse()
        assertThat(app.focused).contains("Northport v Southbay")

        app.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_DOWN)
        assertThat(app.focused).isEqualTo("Arena 12")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the player") { !shows("On now") && shows("Arena 12") }
        assertThat(PlaybackQueue.items.map { it.id }).containsExactly(13L, 12L, 14L).inOrder()
        leavePlayer()
        app.waitFor("the line it was opened from") { "Northport v Southbay" in app.focused }
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `what is still to come opens the guide's own dialog, on either channel`() = runBlocking<Unit> {
        openPageOnTelevision()
        app.reach("Gulls v Terns", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the dialog") { shows("Remind me") && shows("Arena 15") }
        app.reach("Arena 16", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the other channel") { app.words.any { it.endsWith("   Arena 16") } }
        app.reach("Remind me", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page") { !shows("Remind me") }
        assertThat(app.focused).contains("Gulls v Terns")
        app.waitFor("the reminder") { runBlocking(Dispatchers.IO) { graph.database.reminders().upcoming(START) }.isNotEmpty() }
        val reminder = graph.database.reminders().upcoming(START).single()
        assertThat(reminder.channelId).isEqualTo(16)
        assertThat(reminder.startUtcMillis).isEqualTo(START + (2 * DAY_MINUTES + 10) * MINUTE)
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a held OK asks about a match that is on, and presses nothing in the dialog`() {
        openPageOnTelevision()
        app.hold(KEYCODE_DPAD_CENTER)
        app.waitFor("the dialog") { shows("Watch channel") }
        app.settle(1_000)
        assertThat(shows("Watch channel")).isTrue()
        app.reach("Watch channel", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the player") { !shows("On now") && shows("Arena 13") }
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the Menu key asks as well, and Back returns to the line`() {
        openPageOnTelevision()
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_MENU)
        app.waitFor("the dialog") { shows("Watch channel") && shows("Northport v Southbay") }
        app.press(KEYCODE_BACK)
        app.waitFor("the page") { !shows("Watch channel") }
        assertThat(app.focused).contains("Northport v Southbay")
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the guide's preview stops for the page and comes back after it`() {
        settings.setAppMode(AppSettings.AppMode.TV)
        driver = AppDriver(remote = true)
        app.waitFor("the preview") { server.paths.toList() == listOf("/1") && shows("Sports") && server.open.get() == 1 }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.reach("Sports", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page, and the connection back") { shows("On now") && server.open.get() == 0 }
        app.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_DOWN)
        app.settle(millis = 3_000)
        assertThat(server.paths).containsExactly("/1")
        // From the rail as from the page, Back is the way to the guide.
        app.press(KEYCODE_DPAD_LEFT, KEYCODE_BACK)
        app.waitFor("the guide") { !shows("On now") && "News One" in app.focused }
        app.waitFor("the preview again") { server.paths.toList() == listOf("/1", "/1") }
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the preview stops for the page at once, however busy the database is`() {
        settings.setAppMode(AppSettings.AppMode.TV)
        // With one, the guide looks up whether it may still show the channel that was last on.
        settings.setPin("2468")
        driver = AppDriver(remote = true)
        app.waitFor("the preview") { shows("Sports") && server.open.get() == 1 }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.reach("Sports", KEYCODE_DPAD_UP)
        val done = CountDownLatch(1)
        // It answers on a few threads, and all of them have something else to do now.
        repeat(100) { graph.database.queryExecutor.execute { done.await() } }
        val lookup = graph.scope.async { graph.catalogRepository.channel(1) }
        try {
            app.press(KEYCODE_DPAD_CENTER)
            app.waitFor("the connection back") { server.open.get() == 0 }
            assertWithMessage("something was looked up meanwhile").that(lookup.isCompleted).isFalse()
        } finally {
            done.countDown()
        }
        app.waitFor("the page") { shows("Shoreline Open Tennis") }
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the page can be narrowed down to one sport`() {
        openPageOnTelevision()
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo("All sports")
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).isEqualTo("Football")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("football alone") { lines() == listOf("Northport v Southbay", "Classic Matches") }
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("Northport v Southbay")
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo("Football")

        // The choice is still there after the player.
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER)
        app.waitFor("the player") { !shows("On now") && shows("Arena 14") }
        leavePlayer()
        app.waitFor("the line it was opened from") { "Classic Matches" in app.focused }
        assertThat(lines()).containsExactly("Northport v Southbay", "Classic Matches").inOrder()
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `left leads to the rail, right back to the line, and another entry to its channels`() {
        openPageOnTelevision()
        app.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT)
        assertThat(app.focused).isEqualTo("Sports")
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Northport v Southbay")
        // The end of the list is the end: the side rail is for LEFT.
        app.reach("Gulls v Terns", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("Gulls v Terns")

        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Stadium channels", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the channels") { !shows("On now") && shows("Arena 14") }
        assertThat(app.focused).isEqualTo("Stadium channels")
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Arena 11")
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `when the line the remote is on goes, it moves to the next one`() {
        openPageOnTelevision()
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("Northport v Southbay")
        val stadium = runBlocking(Dispatchers.IO) { graph.database.channels().byIds(listOf(11, 12)) }
        settings.setPin("2468")
        settings.setChannelsLocked(stadium, locked = true)
        app.waitFor("the match to go") { "Northport v Southbay" !in lines() }
        app.waitFor("the next line") { "Classic Matches" in app.focused }
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains("Shoreline Open Tennis")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `on a phone it is a chip beside the favourites`() {
        settings.setAppMode(AppSettings.AppMode.PHONE)
        driver = AppDriver(remote = false)
        app.waitFor("the list") { shows("News One") && shows("Sports") }
        app.tap("Sports")
        app.waitFor("the page") { shows("On now") && shows("Shoreline Open Tennis") }
        app.tap("Northport v Southbay")
        app.waitFor("the question") { shows("Watch on") }
        app.tap("Arena 12")
        app.waitFor("the player") { !shows("On now") && shows("Arena 12") }
        leavePlayer()
        app.tap("Gulls v Terns")
        app.waitFor("the dialog") { shows("Remind me") }
        app.press(KEYCODE_BACK)
        app.waitFor("the page again") { !shows("Remind me") && shows("On now") }
        app.press(KEYCODE_BACK)
        app.waitFor("the channels") { !shows("On now") && shows("News One") }
        app.tap("Sports")
        app.waitFor("the page") { shows("On now") }
        app.tap("Stadium channels")
        app.waitFor("the channels") { !shows("On now") && shows("Arena 15") }
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `the entry comes with the first sport in the guide and goes with the last`() = runBlocking<Unit> {
        settings.sportsUntilMillis = 0
        graph.database.programmes().deleteForFeed(1)
        graph.database.programmes().upsertAll(
            listOf(
                programme(1, -30, 60, "The News", "News"),
                programme(2, -10, 20, "The Weather", "Weather"),
            ),
        )
        settings.setAppMode(AppSettings.AppMode.PHONE)
        driver = AppDriver(remote = false)
        app.waitFor("the list") { shows("News One") }
        app.waitFor("no entry") { "Sports" !in app.words }
        graph.database.programmes().upsertAll(listOf(programme(11, -40, 80, "Northport v Southbay", "Football")))
        app.waitFor("the entry") { "Sports" in app.words }
        app.tap("Sports")
        app.waitFor("the page") { shows("On now") }

        settings.setCategoriesOff(setOf(AppSettings.categoryKey(1, "s")), off = true)
        app.waitFor("an empty page") { lines().isEmpty() }
        app.waitFor("no entry, and the channels instead") { "Sports" !in app.words && shows("News One") }
    }

    private companion object {
        const val TELEVISION = "w960dp-h540dp-land-television-xhdpi"
        const val PHONE = "w411dp-h891dp-port-xhdpi"
        const val MINUTE = 60_000L
        const val DAY_MINUTES = 24 * 60
        const val DAY = DAY_MINUTES * MINUTE

        /** One clock for all tests: the app they share remembers the last guide it has seen for a while. */
        val START = System.currentTimeMillis()
        val EVENTS = listOf("Northport v Southbay", "Shoreline Open Tennis", "Classic Matches", "Gulls v Terns")
    }
}
