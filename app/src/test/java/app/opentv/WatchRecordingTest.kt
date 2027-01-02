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
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.RecordingSignals
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.parser.ChannelNameNormalizer
import app.opentv.diagnostics.PlaybackBusy
import app.opentv.player.PlaybackQueue
import app.opentv.player.PlayerController
import app.opentv.radio.FakeStation
import app.opentv.recording.RecordingLiveState
import app.opentv.testing.AppDriver
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app goes over to a recording that has just begun, in the real app on a television, as it does by itself
 * and by its notification. That one's way in is open to every other app on the device, so it must not lead past
 * the PIN. Until 0.17.3 both did.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-hdpi-keyshidden-dpad")
class WatchRecordingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val server = FakeStation()
    private val modeAsBefore = settings.appMode.value
    private val folder: File = Files.createTempDirectory("recordings").toFile()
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
        database.channels().upsertAll(listOf(channel(1, "Harbour News"), channel(2, "Quay News"), channel(4, "Midnight", "n")))
        database.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = 1, streamId = "9", name = "The Long Reef", categoryId = null, posterUrl = null, rating = null, year = 1924,
                    plot = "A lighthouse keeper's year.", durationSeconds = null, containerExtension = "mp3", streamUrl = "${server.url}/film",
                ),
            ),
        )
        // One booked on each channel, under the same number.
        for (channel in listOf(channel(1, "Harbour News"), channel(2, "Quay News"), channel(4, "Midnight", "n"))) {
            database.recordings().insert(
                Recording(
                    id = channel.id, channelId = channel.id, sourceId = 1, channelName = channel.name, title = "Tide tables ${channel.id}",
                    filePath = File(folder, "${channel.id}.mp3").apply { writeBytes(SILENCE) }.path, streamUrl = channel.streamUrl,
                    status = RecordingStatus.SCHEDULED,
                ),
            )
        }
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        RecordingSignals.consumeWatch()
        RecordingLiveState.markInactive(2)
        driver?.close()
        graph.livePlaybackSession.controller.release()
        server.close()
        settings.setAppMode(modeAsBefore)
        settings.setResumeLastChannel(false)
        settings.setRecordingEnabled(true)
        settings.setChannelsLocked(listOf(channel(2, "")), locked = false)
        settings.setHiddenCategories(emptySet())
        settings.clearPin()
        settings.setHiddenUnlocked(false)
        settings.lastChannelId = 0
        PlaybackQueue.items = emptyList()
        ServiceLocator.resetForTests()
        folder.deleteRecursively()
        assertWithMessage("streams open at once").that(server.mostOpen.get()).isAtMost(1)
    }

    private fun channel(id: Long, name: String, category: String = "b") = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, displayName = name, groupKey = ChannelNameNormalizer.groupKeyOf(name),
        categoryId = category, logoUrl = null, epgChannelId = null, number = id.toInt(), streamUrl = "${server.url}/$id", sortIndex = id.toInt(),
    )

    /** What the notification hands over, and what any other app could. */
    private fun notification(id: Long) = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_WATCH_RECORDING, id)

    /** Recording [id] begins, and the app is told so: by the app itself, or [by] its notification. */
    private fun begins(id: Long, by: () -> Unit = { RecordingSignals.requestWatch(id, System.currentTimeMillis()) }) {
        runBlocking { graph.recordingRepository.markStarted(id, System.currentTimeMillis()) }
        by()
    }

    private fun shows(what: String) = app.words.any { what in it }

    private fun waitForGuide() = app.waitFor("the guide") { shows("Bulletins") }

    /** The app with channel 1 on the whole screen. */
    private fun startOnAChannel() {
        driver = AppDriver(remote = true, start = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLAY_CHANNEL, 1L))
        app.waitFor("the channel") {
            server.open.get() == 1 && graph.livePlaybackSession.controller.state.value is PlayerController.State.Playing && !shows("Bulletins")
        }
    }

    private fun waitForRecording(id: Int) {
        app.waitFor("recording $id") { shows("Tide tables $id") }
        app.settle(1_500)
        assertWithMessage("on screen").that(app.words.toString()).doesNotContain("PIN")
        assertWithMessage("streams open").that(server.open.get()).isEqualTo(0)
    }

    private fun waitForTheQuestion() {
        app.waitFor("the question") { shows("Enter PIN") }
        app.settle(1_500)
        assertWithMessage("on screen").that(app.words.toString()).doesNotContain("Tide tables")
        assertWithMessage("streams open").that(server.open.get()).isEqualTo(0)
    }

    private fun lockQuayNews() {
        settings.setPin("2468")
        settings.setChannelsLocked(listOf(channel(2, "Quay News")), locked = true)
    }

    private fun hideLateNight() {
        settings.setPin("2468")
        settings.setHiddenCategories(setOf("name:late night"))
        settings.setHiddenUnlocked(false)
    }

    private fun giveThePin() = app.press(KEYCODE_2, KEYCODE_4, KEYCODE_6, KEYCODE_8)

    /** The first Back may only take the controls off the picture. */
    private fun goBackToTheGuide() {
        for (press in 1..2) if (!shows("Bulletins")) {
            app.press(KEYCODE_BACK)
            app.settle(1_500)
        }
        waitForGuide()
    }

    @Test
    fun `by itself it goes over to one at once, and Back leads to the guide`() {
        startOnAChannel()
        begins(2)
        waitForRecording(2)
        goBackToTheGuide()
        // It would cost the recording the account's one stream.
        assertThat(server.paths).containsExactly("/1")
    }

    @Test
    fun `however long the database takes to say which`() {
        startOnAChannel()
        runBlocking { graph.recordingRepository.markStarted(2, System.currentTimeMillis()) }
        val done = CountDownLatch(1)
        // It answers on a few threads, and all of them have something else to do now.
        repeat(100) { graph.database.queryExecutor.execute { done.await() } }
        try {
            RecordingSignals.requestWatch(2, System.currentTimeMillis())
            app.settle(1_500)
        } finally {
            done.countDown()
        }
        waitForRecording(2)
    }

    @Test
    fun `one of a locked channel asks for the PIN first, with nothing else on meanwhile`() {
        lockQuayNews()
        startOnAChannel()
        begins(2)
        waitForTheQuestion()
        assertThat(shows("Quay News is locked")).isTrue()
        app.press(KEYCODE_2, KEYCODE_4, KEYCODE_6, KEYCODE_3)
        app.waitFor("a no") { shows("Wrong PIN") }
        waitForTheQuestion()
        giveThePin()
        waitForRecording(2)
        // That was for this one, this once.
        assertThat(settings.needsPin(channel(2, "Quay News"))).isTrue()
        goBackToTheGuide()
        app.send(notification(2))
        waitForTheQuestion()
    }

    @Test
    fun `without the PIN there is the guide, and not the channel that was on`() {
        lockQuayNews()
        startOnAChannel()
        begins(2) { app.send(notification(2)) }
        waitForTheQuestion()
        app.press(KEYCODE_BACK)
        waitForGuide()
        app.settle(1_500)
        assertThat(app.words.toString()).doesNotContain("PIN")
        assertThat(server.paths).containsExactly("/1")
        // One of any other channel is still a press away.
        app.send(notification(1))
        waitForRecording(1)
    }

    @Test
    fun `from a category behind the PIN it doesn't even say of which channel`() {
        hideLateNight()
        startOnAChannel()
        app.send(notification(4))
        waitForTheQuestion()
        assertThat(app.words.toString()).doesNotContain("Midnight")
        giveThePin()
        waitForRecording(4)
        assertThat(settings.hiddenUnlocked.value).isFalse()
    }

    @Test
    fun `while hidden categories are being shown, nobody is asked`() {
        hideLateNight()
        settings.setHiddenUnlocked(true)
        startOnAChannel()
        app.send(notification(4))
        waitForRecording(4)
    }

    @Test
    fun `with the app closed too, and not the channel it was left on`() {
        lockQuayNews()
        settings.setResumeLastChannel(true)
        settings.lastChannelId = 1
        driver = AppDriver(remote = true, start = notification(2))
        waitForTheQuestion()
        // Android has ended the app, and puts it up again as it was. (That setting would lead to the channel now.)
        settings.setResumeLastChannel(false)
        app.rebuild()
        waitForTheQuestion()
        giveThePin()
        waitForRecording(2)
        app.rebuild()
        waitForTheQuestion()
        assertThat(server.paths).isEmpty()
    }

    @Test
    fun `one from long ago doesn't keep the last channel from coming back`() {
        settings.setResumeLastChannel(true)
        settings.lastChannelId = 1
        // It began while nobody was there, and Android didn't end the app all night.
        RecordingSignals.requestWatch(2, System.currentTimeMillis() - 3 * 3_600_000)
        driver = AppDriver(remote = true)
        app.waitFor("the channel") { server.paths.lastOrNull() == "/1" && server.open.get() == 1 && !shows("Bulletins") }
        app.settle(1_500)
        assertThat(app.words.toString()).doesNotContain("Tide tables")
    }

    @Test
    fun `one that began after the viewer had left waits for them, with the account's one stream to itself`() {
        startOnAChannel()
        app.leave()
        app.waitFor("the channel to stop") { server.open.get() == 0 }
        begins(2)
        app.settle(3_000)
        val heard = PlaybackBusy.active.value
        app.comeBack()
        waitForRecording(2)
        assertThat(server.paths).containsExactly("/1")
        assertThat(heard).isFalse()
        goBackToTheGuide()
        assertThat(server.paths).containsExactly("/1")
    }

    @Test
    fun `and so it does when the channel was paused`() {
        startOnAChannel()
        app.press(KEYCODE_MEDIA_PLAY_PAUSE)
        app.settle()
        app.leave()
        begins(2)
        app.settle(3_000)
        app.comeBack()
        waitForRecording(2)
        assertThat(server.paths).containsExactly("/1")
    }

    @Test
    fun `and after the guide`() {
        driver = AppDriver(remote = true)
        waitForGuide()
        app.settle(3_000)
        val before = server.paths.toList()
        app.leave()
        begins(2)
        app.settle(3_000)
        assertThat(PlaybackBusy.active.value).isFalse()
        app.comeBack()
        waitForRecording(2)
        assertThat(server.paths).containsExactlyElementsIn(before)
    }

    @Test
    fun `in the place of a film it starts at its own beginning`() {
        // Ten seconds of it are there, and no more come: its clock can't get past them, however long the test takes.
        val recording = File(folder, "2.mp3").apply { writeBytes(SILENCE.copyOf(10 * 16_000)) }
        RecordingLiveState.markActive(2, recording.path)
        watchTheFilm()
        app.settle(60_000)
        assertThat(clock()).matches("[1-9].*")
        val before = server.paths.toList()
        app.leave()
        begins(2)
        app.settle(3_000)
        app.comeBack()
        waitForRecording(2)
        assertThat(server.paths).containsExactlyElementsIn(before)
        assertThat(clock()).startsWith("0:")
    }

    /** How far the player has got, from its bar. */
    private fun clock(): String {
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the clock") { app.words.any(CLOCK::matches) }
        return app.words.first(CLOCK::matches)
    }

    private fun watchTheFilm() {
        driver = AppDriver(remote = true)
        waitForGuide()
        app.reach("Bulletins", KEYCODE_DPAD_LEFT)
        app.press(KEYCODE_DPAD_LEFT)
        app.reach("Movies", KEYCODE_DPAD_DOWN)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the film") { shows("The Long Reef") }
        app.press(KEYCODE_DPAD_RIGHT)
        app.reach("The Long Reef", KEYCODE_DPAD_RIGHT)
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("its page") { "Watch now" in app.focused }
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("it to play") { server.paths.lastOrNull() == "/film" && server.open.get() == 1 }
    }

    @Test
    fun `a film makes room for the question as well`() {
        lockQuayNews()
        watchTheFilm()
        begins(2)
        waitForTheQuestion()
        giveThePin()
        waitForRecording(2)
    }

    @Test
    fun `it doesn't go over once recording has been switched off`() {
        startOnAChannel()
        settings.setRecordingEnabled(false)
        RecordingSignals.requestWatch(2, System.currentTimeMillis())
        app.settle(1_500)
        assertThat(server.open.get()).isEqualTo(1)
        assertThat(RecordingSignals.watch.value).isNull()
        assertThat(app.words.toString()).doesNotContain("Tide tables")
    }

    private companion object {
        val CLOCK = Regex("""\d+:\d\d(:\d\d)?""")

        /** Two minutes of it, in whole frames of MP3. */
        val SILENCE = ByteArray(120 * 16_000).also { all ->
            for (at in all.indices step 384) if (at + 4 <= all.size) byteArrayOf(-1, 0xFB.toByte(), 0x94.toByte(), 0).copyInto(all, at)
        }
    }
}
