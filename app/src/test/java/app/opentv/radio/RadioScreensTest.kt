/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_2
import android.view.KeyEvent.KEYCODE_4
import android.view.KeyEvent.KEYCODE_6
import android.view.KeyEvent.KEYCODE_8
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_CHANNEL_DOWN
import android.view.KeyEvent.KEYCODE_CHANNEL_UP
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY
import android.view.KeyEvent.KEYCODE_MEDIA_STOP
import androidx.test.core.app.ApplicationProvider
import app.opentv.cast.CastDevice
import app.opentv.cast.CastRequest
import app.opentv.cast.CastState
import app.opentv.core.AppSettings
import app.opentv.core.PlayerAction
import app.opentv.core.PlayerButton
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.player.PlaybackQueue
import app.opentv.testing.AppDriver
import app.opentv.testing.stopAndWait
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Radio screens in the real app, its real players tuned to a server on this machine: what somebody
 * does with a remote, or a finger, and what should come of it. The account behind it all allows one
 * connection, so there must never be two streams open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RadioScreensTest {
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
        settings.radioNotificationAsked = false
        PlaybackQueue.items = emptyList()
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        database.categories().upsertAll(
            listOf(
                Category("b", 1, "Bulletins", StreamKind.LIVE),
                Category("r", 1, "Local stations", StreamKind.LIVE),
                Category("m", 1, "Music stations", StreamKind.LIVE),
            ),
        )
        database.channels().upsertAll(
            listOf(channel(1, "News One", "b"), channel(2, "News Two", "b")) +
                (11L..18L).map { channel(it, "Harbour $it", "r", radio = true) } +
                (21L..24L).map { channel(it, "Quay $it", "m", radio = true) },
        )
        val now = System.currentTimeMillis()
        database.programmes().upsertAll(
            listOf(
                Programme(feedId = 1, epgChannelId = "g11", startUtcMillis = now - 600_000, endUtcMillis = now + 1_800_000, title = "Breakfast at the quay"),
                Programme(feedId = 1, epgChannelId = "g11", startUtcMillis = now + 1_800_000, endUtcMillis = now + 3_600_000, title = "Morning tide"),
            ),
        )
    }

    @After
    fun tearDown() {
        graph.radio.stop()
        graph.castManager.stopAndWait()
        driver?.close()
        server.close()
        settings.setAppMode(modeAsBefore)
        settings.clearPin()
        settings.resetPlayerButtons()
        settings.setChannelsLocked(runBlocking { graph.database.channels().byIds(listOf(11)) }, locked = false)
        settings.setCategoriesOff(settings.offCategories.value, off = false)
        settings.lastChannelId = 0
        PlaybackQueue.items = emptyList()
        runBlocking(Dispatchers.IO) { graph.database.clearAllTables() }
        assertWithMessage("streams open at once").that(server.mostOpen.get()).isAtMost(1)
    }

    private fun channel(id: Long, name: String, category: String, radio: Boolean = false) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = category, logoUrl = null,
        epgChannelId = "g$id", number = id.toInt(), streamUrl = "${server.url}/$id", radio = radio, sortIndex = id.toInt(),
    )

    private fun launchOnTelevision() {
        settings.setAppMode(AppSettings.AppMode.TV)
        driver = AppDriver(remote = true)
    }

    private fun launchOnPhone() {
        settings.setAppMode(AppSettings.AppMode.PHONE)
        driver = AppDriver(remote = false)
    }

    private fun waitForPlaying(name: String) =
        app.waitFor("$name to play, at ${graph.radio.state.value}, ${server.paths}") {
            graph.radio.state.value?.let { it.station.name == name && it.phase == RadioPhase.PLAYING } == true
        }

    private fun shows(what: String) = app.words.any { what in it }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `on a television, the page, a station, and the bar that leads back to it`() {
        launchOnTelevision()
        app.waitFor("the Radio tab") { "Radio" in app.words }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Radio", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page") { shows("Local stations") && shows("Breakfast at the quay") }

        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Quay 24", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        waitForPlaying("Quay 24")
        app.waitFor("the song") { shows("The Example Band - A Song") }
        assertThat(app.focused).isEqualTo("Pause")

        // Back to the card it was opened from, with the station still on.
        app.press(KEYCODE_BACK)
        app.waitFor("the card") { "Quay 24" in app.focused }
        waitForPlaying("Quay 24")
        assertThat(app.words.last()).isEqualTo("Switch off")

        // The bar is below the page, and below the rail.
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("The Example Band - A Song")
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).contains("Quay 2")
        repeat(4) { if ("Quay" in app.focused) app.press(KEYCODE_DPAD_LEFT) }
        app.reach("Settings", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("The Example Band - A Song")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the station's screen") { app.focused == "Pause" }
        assertThat(server.paths).containsNoDuplicates()

        app.reach("Switch off", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page without the bar") { shows("Local stations") && !shows("Switch off") }
        assertThat(graph.radio.state.value).isNull()
        app.waitFor("the connection back") { server.open.get() == 0 }
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a held OK makes a favourite and takes it off again, one at a time`() {
        fun favourites() = runBlocking(Dispatchers.IO) { graph.database.channels().byIds((11L..24L).toList()) }
            .filter { it.favourite }.map { it.name }
        launchOnTelevision()
        app.waitFor("the Radio tab") { "Radio" in app.words }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Radio", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page") { shows("Local stations") }
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Harbour 11", KEYCODE_DPAD_UP)
        app.hold(KEYCODE_DPAD_CENTER)
        app.waitFor("a favourite") { shows("★ Favourites") }
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("Harbour 12")
        app.hold(KEYCODE_DPAD_CENTER)
        app.waitFor("two favourites") { favourites() == listOf("Harbour 11", "Harbour 12") }
        assertThat(app.focused).contains("Harbour 12")

        // On their own cards, above. One goes, the other moves up to where it was.
        app.press(KEYCODE_DPAD_UP)
        app.reach("Harbour 11", KEYCODE_DPAD_LEFT)
        app.hold(KEYCODE_DPAD_CENTER)
        app.waitFor("the other one alone") { favourites() == listOf("Harbour 12") && "Harbour 12" in app.focused }
        app.hold(KEYCODE_DPAD_CENTER)
        app.waitFor("none, and the first station") { !shows("★ Favourites") && "Harbour 11" in app.focused }
        assertThat(favourites()).isEmpty()
        assertThat(graph.radio.state.value).isNull()

        // The end of the page is the end, unless there is a bar below it.
        app.reach("Quay 24", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_DOWN)
        assertThat(app.focused).contains("Quay 24")
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the station the remote is on goes, and then all of them`() {
        launchOnTelevision()
        app.waitFor("the Radio tab") { "Radio" in app.words }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Radio", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the page") { shows("Local stations") }
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Quay 21", KEYCODE_DPAD_DOWN)

        val stations = setOf(AppSettings.categoryKey(1, "r"), AppSettings.categoryKey(1, "m"))
        settings.setCategoriesOff(setOf(AppSettings.categoryKey(1, "m")), off = true)
        app.waitFor("a neighbour") { !shows("Music stations") && "Harbour" in app.focused }
        settings.setCategoriesOff(stations, off = true)
        app.waitFor("Live TV") { "Radio" !in app.words && shows("Bulletins") }
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a list from Live TV is stepped through, television and radio alike`() {
        launchOnTelevision()
        app.waitFor("the guide") { "News One" in app.focused }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.reach("All channels", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Harbour 11", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        waitForPlaying("Harbour 11")
        assertThat(shows("Breakfast at the quay")).isTrue()

        app.press(KEYCODE_MEDIA_PAUSE)
        app.waitFor("the pause") { app.focused == "Play" }
        app.press(KEYCODE_MEDIA_PLAY)
        app.waitFor("playing again") { app.focused == "Pause" }

        app.press(KEYCODE_DPAD_UP)
        app.waitFor("a television channel") { server.paths.last() == "/2" && graph.radio.state.value == null }
        app.waitFor("its name") { shows("News Two") }
        app.press(KEYCODE_DPAD_DOWN)
        waitForPlaying("Harbour 11")
        app.press(KEYCODE_CHANNEL_UP)
        waitForPlaying("Harbour 12")
        app.press(KEYCODE_CHANNEL_DOWN)
        waitForPlaying("Harbour 11")

        app.press(KEYCODE_MEDIA_STOP)
        app.waitFor("the guide, where it was") { "Harbour 11" in app.focused }
        assertThat(graph.radio.state.value).isNull()
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a held OK that goes on from a picture to a station doesn't pause it as well`() {
        settings.setPlayerHold(PlayerButton.OK, PlayerAction.NEXT_CHANNEL)
        launchOnTelevision()
        app.waitFor("the guide") { "News One" in app.focused }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.reach("All channels", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("News Two", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the channel before the stations, and no buttons") { server.paths.last() == "/2" && !shows("News One") && !shows("Pause") }

        app.hold(KEYCODE_DPAD_CENTER) { graph.radio.state.value?.phase == RadioPhase.PLAYING && app.focused == "Pause" }
        app.settle(1_000)
        waitForPlaying("Harbour 11")
        assertThat(app.focused).isEqualTo("Pause")
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `the guide's preview gives way to the radio and comes back after it`() {
        launchOnTelevision()
        app.waitFor("the preview") { server.paths.toList() == listOf("/1") && server.open.get() == 1 }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.reach("Local stations", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Harbour 11", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        waitForPlaying("Harbour 11")

        app.press(KEYCODE_BACK)
        app.waitFor("the guide") { "Harbour 11" in app.focused && shows("Switch off") }
        app.reach("Local stations", KEYCODE_DPAD_LEFT)
        app.reach("Bulletins", KEYCODE_DPAD_UP)
        app.press(KEYCODE_DPAD_CENTER)
        app.press(KEYCODE_DPAD_RIGHT)
        assertThat(app.focused).contains("News One")
        app.settle(millis = 3_000)
        assertThat(server.paths).containsExactly("/1", "/11").inOrder()
        waitForPlaying("Harbour 11")

        graph.radio.stop()
        app.waitFor("the preview again") { server.paths.toList() == listOf("/1", "/11", "/1") }
    }

    @Test
    @Config(qualifiers = TELEVISION)
    fun `a locked station is asked the PIN for, and Back leaves it alone`() = runBlocking<Unit> {
        settings.setPin("2468")
        settings.setChannelsLocked(graph.database.channels().byIds(listOf(11)), locked = true)
        launchOnTelevision()
        app.waitFor("the guide") { "News One" in app.focused }
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.reach("Local stations", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("Harbour 11", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the PIN pad") { shows("Harbour 11 is locked") }
        app.press(KEYCODE_BACK)
        app.waitFor("the guide again") { "Harbour 11" in app.focused }
        assertThat(server.paths).doesNotContain("/11")

        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the PIN pad again") { shows("Harbour 11 is locked") }
        app.press(KEYCODE_2, KEYCODE_4, KEYCODE_6, KEYCODE_8)
        waitForPlaying("Harbour 11")
        // Next goes past the locked ones, and this one is locked again once another is on.
        app.press(KEYCODE_CHANNEL_UP)
        waitForPlaying("Harbour 12")
        assertThat(settings.needsPin(graph.database.channels().byIds(listOf(11)).single())).isTrue()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `on a phone it plays on behind a bar, whatever the answer about notifications`() {
        launchOnPhone()
        app.waitFor("the Radio tab") { "Radio" in app.words }
        app.tap("Radio")
        app.waitFor("the page") { shows("Harbour 12") }
        assertThat(settings.radioNotificationAsked).isFalse()
        app.tap("Harbour 12")
        waitForPlaying("Harbour 12")
        app.waitFor("the question about notifications") { settings.radioNotificationAsked }
        app.tap("Next")
        waitForPlaying("Harbour 13")

        app.press(KEYCODE_BACK)
        app.waitFor("the page with the bar") { shows("Local stations") && shows("Switch off") }
        app.tap("Pause")
        app.waitFor("the pause") { graph.radio.state.value?.phase == RadioPhase.PAUSED }
        app.tap("Switch off")
        app.waitFor("the page without the bar") { !shows("Switch off") }
        assertThat(server.paths).containsExactly("/12", "/13").inOrder()
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `while casting, a station goes to the television, and is heard here once that is over`() = Television().use { television ->
        launchOnPhone()
        app.waitFor("the Radio tab") { "Radio" in app.words }
        graph.castManager.cast(television.device, CastRequest("http://127.0.0.1:9/film", "A film", "OpenTV", live = false))
        app.tap("Radio")
        app.waitFor("the page") { shows("Harbour 11") }
        app.tap("Harbour 11")
        app.waitFor("the station's turn") { (graph.castManager.state.value as? CastState.Connecting)?.title == "Harbour 11" }
        television.hangUp()
        app.waitFor("its stream, for the television") { server.paths.toList() == listOf("/11") }
        assertThat(graph.radio.state.value).isNull()

        television.close()
        app.waitFor("the end of the cast") { "Watch here" in app.words && server.open.get() == 0 }
        app.tap("Watch here")
        waitForPlaying("Harbour 11")
        assertThat(app.words).contains("Pause")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun `the tab goes when the last station is switched off, and comes back with it`() {
        launchOnPhone()
        app.waitFor("the Radio tab") { "Radio" in app.words }
        val stations = setOf(AppSettings.categoryKey(1, "r"), AppSettings.categoryKey(1, "m"))
        settings.setCategoriesOff(setOf(stations.first()), off = true)
        app.settle()
        assertThat(app.words).contains("Radio")
        settings.setCategoriesOff(stations, off = true)
        app.waitFor("no Radio tab") { "Radio" !in app.words }
        assertThat(app.words).containsAtLeast("Live TV", "Library")
        settings.setCategoriesOff(stations, off = false)
        app.waitFor("the Radio tab again") { "Radio" in app.words }
    }

    /** A Chromecast that takes the call and says nothing, until it hangs up. */
    private class Television : Closeable {
        private val socket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        private val callers = CopyOnWriteArrayList<Socket>()
        val device = CastDevice("Television", "127.0.0.1", socket.localPort)

        init {
            thread(isDaemon = true) { while (true) callers += runCatching { socket.accept() }.getOrNull() ?: break }
        }

        fun hangUp() = callers.forEach(Socket::close)

        override fun close() {
            socket.close()
            hangUp()
        }
    }

    private companion object {
        const val TELEVISION = "w960dp-h540dp-land-television-xhdpi"
        const val PHONE = "w411dp-h891dp-port-xhdpi"
    }
}
