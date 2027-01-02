/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.KeyEvent.KEYCODE_2
import android.view.KeyEvent.KEYCODE_3
import android.view.KeyEvent.KEYCODE_4
import android.view.KeyEvent.KEYCODE_6
import android.view.KeyEvent.KEYCODE_8
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_CHANNEL_UP
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.PlayRequests
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Reminder
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.player.PlaybackQueue
import app.opentv.player.PlayerController
import app.opentv.radio.FakeStation
import app.opentv.recording.RecordingService
import app.opentv.reminders.ReminderAlerts
import app.opentv.testing.AppDriver
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The channel that a reminder leads to, in the real app on a television: by "Switch" in the app's own
 * alert, and by the notification. The notification's way in is open to every other app on the device, so
 * it must not lead past the PIN.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-hdpi-keyshidden-dpad")
class ReminderChannelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val server = FakeStation()
    private val modeAsBefore = settings.appMode.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
        settings.setAppMode(AppSettings.AppMode.TV)
        settings.lastChannelId = 0
        PlaybackQueue.items = emptyList()
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        database.categories().upsertAll(
            listOf(
                Category("b", 1, "Bulletins", StreamKind.LIVE),
                Category("n", 1, "Late night", StreamKind.LIVE),
            ),
        )
        database.channels().upsertAll(
            listOf(channel(1, "Harbour News"), channel(2, "Quay News"), channel(3, "Lagoon News"), channel(4, "Midnight", "n")),
        )
        database.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = 1, streamId = "9", name = "The Long Reef", categoryId = null, posterUrl = null, rating = null, year = 1924,
                    plot = "A lighthouse keeper's year.", durationSeconds = null, containerExtension = "mp3", streamUrl = "${server.url}/film",
                ),
            ),
        )
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        ReminderAlerts.due.value.forEach { ReminderAlerts.dismiss(it.id) }
        PlayRequests.channelId.value?.let(PlayRequests::done)
        driver?.close()
        graph.livePlaybackSession.controller.release()
        server.close()
        settings.setAppMode(modeAsBefore)
        settings.setResumeLastChannel(false)
        settings.setExternalPlayerDefault(false)
        settings.setChannelsLocked(listOf(channel(2, ""), channel(5, "")), locked = false)
        settings.setHiddenCategories(emptySet())
        settings.clearPin()
        settings.setHiddenUnlocked(false)
        settings.lastChannelId = 0
        PlaybackQueue.items = emptyList()
        ServiceLocator.resetForTests()
        assertWithMessage("streams open at once").that(server.mostOpen.get()).isAtMost(1)
    }

    private fun channel(id: Long, name: String, category: String = "b") = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, groupKey = ChannelNameNormalizer.groupKeyOf(name), categoryId = category,
        logoUrl = null, epgChannelId = null, number = id.toInt(), streamUrl = "${server.url}/$id", sortIndex = id.toInt(),
    )

    /** What the notification hands over, and what any other app could. */
    private fun notification(id: Long) = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLAY_CHANNEL, id)

    private fun start(with: Intent? = null, remote: Boolean = true) {
        driver = AppDriver(remote, start = with ?: Intent())
        if (with == null) waitForGuide()
    }

    /** The app's own alert comes up for channel [id], and is answered with "Switch". */
    private fun switchTo(id: Long, by: () -> Unit = { app.press(KEYCODE_DPAD_CENTER) }) {
        val now = System.currentTimeMillis()
        ReminderAlerts.post(
            Reminder(
                id = id, channelId = id, channelName = "Channel $id", title = "Tide tables", startUtcMillis = now + 60_000,
                endUtcMillis = now + 1_800_000,
            ),
        )
        app.waitFor("the alert") { shows("Dismiss") }
        app.settle()
        by()
    }

    private fun shows(what: String) = app.words.any { what in it }

    private fun waitForGuide() = app.waitFor("the guide") { shows("Bulletins") }

    /** Whether [path] is the one thing that comes from the provider. */
    private fun onlyOpen(path: String) = server.paths.lastOrNull() == path && server.open.get() == 1

    /** Until channel [id] plays on the whole screen, and for long enough that nothing is left of the page before. */
    private fun waitForFullScreen(id: Int) {
        val player = graph.livePlaybackSession.controller
        fun there() = onlyOpen("/$id") && player.state.value is PlayerController.State.Playing && !shows("Bulletins")
        runCatching { app.waitFor("channel $id") { there() } }
        app.settle(1_500)
        assertWithMessage("on air after ${server.paths}, with ${server.open.get()} open, ${player.state.value} and ${app.words} on screen")
            .that(there()).isTrue()
    }

    /** Back, once it has nothing left to take off the picture first. */
    private fun goBack() {
        app.waitFor("the picture alone") { app.words.isEmpty() }
        app.press(KEYCODE_BACK)
    }

    private fun openTab(name: String) {
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach(name, KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
    }

    private fun hideLateNight() {
        settings.setPin("2468")
        settings.setHiddenCategories(setOf("name:late night"))
        settings.setHiddenUnlocked(false)
    }

    @Test
    fun `a channel from a category behind the PIN opens with the PIN only`() {
        hideLateNight()
        start()
        app.send(notification(4))
        app.waitFor("the question") { shows("Enter PIN") }
        app.settle(1_500)
        // It says nothing about what is behind it: any app can ask for any number.
        assertThat(shows("Midnight")).isFalse()
        app.press(KEYCODE_BACK)
        app.settle(1_500)
        assertThat(shows("Enter PIN")).isFalse()

        app.send(notification(4))
        app.waitFor("the question again") { shows("Enter PIN") }
        app.press(KEYCODE_2, KEYCODE_4, KEYCODE_6, KEYCODE_3)
        app.waitFor("a no") { shows("Wrong PIN") }
        assertThat(server.paths).doesNotContain("/4")
        app.press(KEYCODE_2, KEYCODE_4, KEYCODE_6, KEYCODE_8)
        waitForFullScreen(4)

        // That was for this channel, this once.
        assertThat(settings.hiddenUnlocked.value).isFalse()
        goBack()
        waitForGuide()
        app.send(notification(4))
        app.waitFor("the question again") { shows("Enter PIN") }
    }

    @Test
    fun `nor does the guide go back to one once it is hidden again`() {
        hideLateNight()
        settings.setHiddenUnlocked(true)
        start(with = notification(4))
        waitForFullScreen(4)
        goBack()
        waitForGuide()
        staysHiddenAfterTheNextStart()
    }

    @Test
    fun `nor does the player, when Android puts it up again as it was`() {
        hideLateNight()
        settings.setHiddenUnlocked(true)
        start(with = notification(4))
        waitForFullScreen(4)
        staysHiddenAfterTheNextStart()
    }

    private fun staysHiddenAfterTheNextStart() {
        settings.setHiddenUnlocked(false)
        val before = server.paths.size
        app.rebuild()
        waitForGuide()
        app.settle(1_500)
        assertThat(server.paths.drop(before)).doesNotContain("/4")
        // Back leads to the channel that was last on, but not to this one.
        app.press(KEYCODE_BACK)
        app.settle(1_500)
        assertThat(server.paths.drop(before)).doesNotContain("/4")
        assertThat(shows("Midnight")).isFalse()
    }

    @Test
    fun `any other channel is put up again as it was`() {
        hideLateNight()
        start(with = notification(1))
        waitForFullScreen(1)
        val before = server.paths.size
        app.rebuild()
        app.waitFor("the channel again") { server.paths.drop(before).contains("/1") }
        app.settle(1_500)
        assertThat(shows("Bulletins")).isFalse()
    }

    @Test
    fun `nor with the app closed`() {
        hideLateNight()
        start(with = notification(4))
        app.waitFor("the question") { shows("Enter PIN") }
        app.settle(1_500)
        assertThat(server.paths).doesNotContain("/4")
        app.press(KEYCODE_2, KEYCODE_4, KEYCODE_6, KEYCODE_8)
        waitForFullScreen(4)
    }

    @Test
    fun `while hidden categories are being shown, it opens as from the list`() {
        hideLateNight()
        settings.setHiddenUnlocked(true)
        start()
        app.send(notification(4))
        waitForFullScreen(4)
    }

    @Test
    fun `Switch changes the channel that is on, and Back leads out of it`() {
        start(with = notification(1))
        waitForFullScreen(1)
        switchTo(2)
        waitForFullScreen(2)
        // For the one that is on already nothing changes.
        switchTo(2)
        waitForFullScreen(2)
        assertThat(server.paths).containsExactly("/1", "/2").inOrder()
        goBack()
        waitForGuide()
    }

    @Test
    fun `so does the notification, also back to a channel that the viewer has left since`() {
        start(with = notification(1))
        waitForFullScreen(1)
        app.press(KEYCODE_CHANNEL_UP)
        waitForFullScreen(2)
        app.send(notification(1))
        waitForFullScreen(1)
        goBack()
        waitForGuide()
    }

    @Test
    fun `with the app closed it opens there, and not on the channel it was left on`() {
        settings.setResumeLastChannel(true)
        settings.lastChannelId = 1
        start(with = notification(2))
        waitForFullScreen(2)
        goBack()
        waitForGuide()
        // With that it is over, though Android hands the same notification over once more. (The setting would
        // lead back to the channel by itself now.)
        settings.setResumeLastChannel(false)
        app.rebuild()
        waitForGuide()
        app.settle(1_500)
        assertThat(shows("Bulletins")).isTrue()
    }

    @Test
    fun `a locked channel asks for the PIN in its own way`() {
        // As good as the other copy, so the player doesn't list it. The app may go on to it by itself all the same.
        val copy = channel(5, "Quay News", "n")
        runBlocking { graph.database.channels().upsertAll(listOf(copy)) }
        settings.setPin("2468")
        settings.setChannelsLocked(listOf(channel(2, "Quay News"), copy), locked = true)
        start(with = notification(1))
        waitForFullScreen(1)
        switchTo(2)
        app.waitFor("the PIN pad") { shows("Quay News is locked") }
        app.settle(1_500)
        assertThat(server.paths).doesNotContain("/2")
        assertThat(server.open.get()).isEqualTo(0)
        app.press(KEYCODE_2, KEYCODE_4, KEYCODE_6, KEYCODE_8)
        waitForFullScreen(2)
        assertThat(settings.needsPin(copy)).isFalse()
    }

    @Test
    fun `a film gives way to it, and is there again after Back`() {
        start()
        openTab("Movies")
        app.waitFor("the film") { shows("The Long Reef") }
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("The Long Reef", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("its page") { "Watch now" in app.focused }
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("it to play") { onlyOpen("/film") }
        switchTo(2)
        waitForFullScreen(2)
        goBack()
        app.waitFor("the film again") { onlyOpen("/film") }
        app.settle(1_500)
        assertThat(onlyOpen("/film")).isTrue()
    }

    @Test
    fun `a recording that it would cut short is asked about`() {
        start()
        val id = runBlocking {
            graph.database.recordings().insert(
                Recording(
                    channelId = 3, sourceId = 1, channelName = "Lagoon News", title = "Harbour lights", filePath = "", streamUrl = "",
                    status = RecordingStatus.RECORDING,
                ),
            )
        }
        app.settle(1_000)
        switchTo(2)
        app.waitFor("the question") { shows("stop your recording of “Harbour lights”") }
        // An alert can count down and switch by itself, with nobody there to answer this.
        assertThat(app.focused).isEqualTo("Keep recording")
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the guide") { !shows("Harbour lights") }
        assertThat(server.paths).doesNotContain("/2")
        val android = shadowOf(context as Application)
        assertThat(generateSequence { android.nextStartedService }.filter { it.component?.className == RecordingService::class.java.name }.toList()).isEmpty()

        switchTo(2)
        app.waitFor("the question") { shows("stop your recording of “Harbour lights”") }
        app.press(KEYCODE_DPAD_UP)
        assertThat(app.focused).isEqualTo("Watch live (stop recording)")
        app.press(KEYCODE_DPAD_CENTER)
        waitForFullScreen(2)
        val stopped = generateSequence { android.nextStartedService }.filter { it.component?.className == RecordingService::class.java.name }
        assertThat(stopped.map { it.getLongExtra("recordingId", -1) }.toList()).containsExactly(id)
    }

    @Test
    fun `the player the viewer has chosen gets it`() {
        settings.setExternalPlayerDefault(true)
        start()
        switchTo(2)
        val android = shadowOf(context as Application)
        var opened: Intent? = null
        app.waitFor("the other app") { android.nextStartedActivity?.let { opened = it } != null }
        assertThat(opened!!.dataString).isEqualTo("${server.url}/2")
        assertThat(server.paths).doesNotContain("/2")
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    fun `cancelling a notification PIN resumes the existing channel`() {
        settings.setAppMode(AppSettings.AppMode.PHONE)
        hideLateNight()
        start(with = notification(1), remote = false)
        waitForFullScreen(1)
        app.send(notification(4))
        app.waitFor("the question") { shows("Enter PIN") }
        app.waitFor("the previous stream to close") { server.open.get() == 0 }
        app.press(KEYCODE_BACK)
        waitForFullScreen(1)
        assertThat(server.paths).containsExactly("/1", "/1").inOrder()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    fun `on a phone`() {
        settings.setAppMode(AppSettings.AppMode.PHONE)
        hideLateNight()
        start(with = notification(1), remote = false)
        waitForFullScreen(1)
        switchTo(3) { app.tap("Switch") }
        waitForFullScreen(3)
        app.send(notification(4))
        app.waitFor("the question") { shows("Enter PIN") }
        assertThat(server.paths).doesNotContain("/4")
        for (digit in listOf("2", "4", "6", "8")) app.tap(digit)
        waitForFullScreen(4)
        goBack()
        waitForGuide()
        assertThat(server.paths).containsExactly("/1", "/3", "/4").inOrder()
    }
}
