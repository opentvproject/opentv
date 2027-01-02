/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.AudioManager.AUDIOFOCUS_GAIN
import android.media.AudioManager.AUDIOFOCUS_LOSS
import android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_CHANNEL_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
import androidx.test.core.app.ApplicationProvider
import app.opentv.cast.CastDevice
import app.opentv.cast.CastRequest
import app.opentv.cast.CastState
import app.opentv.core.AppSettings
import app.opentv.MainActivity
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.radio.FakeStation
import app.opentv.player.PlayerController
import app.opentv.testing.AppDriver
import app.opentv.testing.stopAndWait
import com.google.common.truth.Truth.assertThat
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Every app that plays asks Android for the sound, and whoever had it stops (issue #151). The real app on a
 * television, where the guide has a preview, from there to full screen and back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class SharedSoundTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val android = shadowOf(context.getSystemService(AudioManager::class.java))
    private val graph get() = ServiceLocator.get(context)
    private val settings get() = graph.settings
    private val player get() = graph.livePlaybackSession.controller.player
    private val server = FakeStation()
    private val modeAsBefore = settings.appMode.value
    private var driver: AppDriver? = null
    private val app get() = driver!!

    @Before
    fun setUp() = runBlocking<Unit> {
        // So that the app talks to this test's Android.
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
        settings.setAppMode(AppSettings.AppMode.TV)
        settings.lastChannelId = 0
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        database.channels().upsertAll(listOf(channel(1, "Harbour"), channel(2, "Quay")))
    }

    @After
    fun tearDown() {
        graph.castManager.stopAndWait()
        driver?.close()
        graph.livePlaybackSession.controller.release()
        server.close()
        settings.setAppMode(modeAsBefore)
        settings.setGuidePreviewSound(false)
        settings.lastChannelId = 0
        ServiceLocator.resetForTests()
    }

    private fun channel(id: Long, name: String) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = "b", logoUrl = null,
        epgChannelId = null, number = id.toInt(), streamUrl = "${server.url}/$id", sortIndex = id.toInt(),
    )

    private fun shows(what: String) = app.words.any { what in it }

    private fun openGuide(previewSound: Boolean = false) {
        settings.setGuidePreviewSound(previewSound)
        driver = AppDriver(remote = true)
        app.waitFor("the preview") { "Harbour" in app.focused && player.isPlaying }
    }

    /** Full screen has nothing on it but its own channel. */
    private fun openFullScreen() {
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("full screen") { !shows("Quay") }
        app.settle()
    }

    private fun backToGuide(otherRow: String = "Quay") {
        // Back may dismiss the banner first. Only the guide shows the other channel.
        for (press in 1..4) if (!shows(otherRow)) app.press(KEYCODE_BACK)
        app.waitFor("the guide") { shows(otherRow) }
    }

    /** What Android tells whoever asked last. */
    private fun androidSays(change: Int) {
        android.lastAudioFocusRequest.listener.onAudioFocusChange(change)
        app.settle()
    }

    @Test
    fun `a silent preview leaves music from another app alone, and full screen stops it`() {
        openGuide()
        assertThat(android.lastAudioFocusRequest).isNull()

        openFullScreen()
        assertThat(android.lastAudioFocusRequest?.audioFocusRequest?.focusGain).isEqualTo(AUDIOFOCUS_GAIN)
        assertThat(android.lastAbandonedAudioFocusRequest).isNull()

        backToGuide()
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()
        // It is the same stream all along.
        assertThat(player.isPlaying).isTrue()
        assertThat(server.paths).containsExactly("/1")
    }

    @Test
    fun `a preview with sound asks for it, and full screen keeps it`() {
        openGuide(previewSound = true)
        val asked = android.lastAudioFocusRequest
        assertThat(asked).isNotNull()
        openFullScreen()
        backToGuide()
        assertThat(android.lastAudioFocusRequest).isSameInstanceAs(asked)
        assertThat(android.lastAbandonedAudioFocusRequest).isNull()
    }

    @Test
    fun `full screen releases its stream and sound in the background and plays again on return`() {
        openGuide()
        openFullScreen()
        val controller = graph.livePlaybackSession.controller
        repeat(2) {
            app.leave()
            app.waitFor("the provider connection to close") { server.open.get() == 0 }
            assertThat(controller.state.value).isEqualTo(PlayerController.State.Idle)
            assertThat(player.mediaItemCount).isEqualTo(0)
            assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()

            app.comeBack()
            app.waitFor("the channel to resume") { player.isPlaying && server.open.get() == 1 }
        }
        assertThat(server.paths).containsExactly("/1", "/1", "/1").inOrder()
        assertThat(server.mostOpen.get()).isEqualTo(1)
    }

    @Test
    fun `a manually paused channel does not start playing when the app returns`() {
        settings.setLivePauseEnabled(false)
        openGuide()
        openFullScreen()
        app.press(KEYCODE_MEDIA_PAUSE)
        assertThat(player.playWhenReady).isFalse()

        app.leave()
        app.waitFor("the paused connection to close") { server.open.get() == 0 }
        app.comeBack()
        app.waitFor("the paused channel to be prepared") { player.mediaItemCount == 1 }
        assertThat(player.playWhenReady).isFalse()
        assertThat(graph.livePlaybackSession.controller.isPaused).isTrue()
    }

    @Test
    fun `another activity covering full screen stops playback before onStop`() {
        openGuide()
        openFullScreen()
        app.leave(stop = false)
        app.waitFor("the covered stream to close") { server.open.get() == 0 }
        assertThat(player.mediaItemCount).isEqualTo(0)
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()

        app.comeBack(start = false)
        app.waitFor("the uncovered channel to resume") { player.isPlaying && server.open.get() == 1 }
    }

    @Test
    fun `a notification for a missing channel resumes the existing channel`() {
        openGuide()
        openFullScreen()
        app.send(Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLAY_CHANNEL, 999L))
        app.waitFor("the existing channel to resume") { player.isPlaying && server.open.get() == 1 }
        assertThat(settings.lastChannelId).isEqualTo(1L)
        assertThat(server.paths).containsExactly("/1", "/1").inOrder()
    }

    @Test
    fun `browsing another row leaves the current preview alone until OK and shares its replacement`() {
        // Before the first tune even the current-channel preview follows the highlighted row.
        settings.lastChannelId = 1L
        openGuide()
        app.press(KEYCODE_DPAD_DOWN)
        app.waitFor("the other row") { "Quay" in app.focused }
        app.settle(1_000)
        assertThat(server.paths).containsExactly("/1")

        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the other channel in full screen") {
            !shows("Harbour") && "/2" in server.paths && player.isPlaying
        }
        backToGuide(otherRow = "Harbour")
        app.waitFor("the preview on Quay") { "Quay" in app.focused && player.isPlaying }
        assertThat(settings.lastChannelId).isEqualTo(2L)
        assertThat(server.paths).containsExactly("/1", "/2").inOrder()
        assertThat(server.mostOpen.get()).isEqualTo(1)
    }

    @Test
    fun `a full screen channel change survives repeated trips through the preview on one connection`() {
        openGuide(previewSound = true)
        openFullScreen()
        app.press(KEYCODE_CHANNEL_DOWN)
        app.waitFor("the next channel to play") { "/2" in server.paths && player.isPlaying }
        repeat(2) {
            backToGuide(otherRow = "Harbour")
            app.waitFor("the guide on Quay") { "Quay" in app.focused && player.isPlaying }
            app.press(KEYCODE_DPAD_CENTER)
            app.waitFor("Quay back in full screen") { !shows("Harbour") && player.isPlaying }
            app.settle()
        }
        assertThat(settings.lastChannelId).isEqualTo(2L)
        assertThat(server.paths).containsExactly("/1", "/2").inOrder()
        assertThat(server.mostOpen.get()).isEqualTo(1)
    }

    @Test
    fun `a channel pauses when another app starts to play, and can be set going again`() {
        openGuide()
        openFullScreen()
        val asked = android.lastAudioFocusRequest
        androidSays(AUDIOFOCUS_LOSS)
        assertThat(player.playWhenReady).isFalse()

        app.tap("Play")
        assertThat(player.playWhenReady).isTrue()
        assertThat(android.lastAudioFocusRequest).isNotSameInstanceAs(asked)

        // So does the next channel.
        androidSays(AUDIOFOCUS_LOSS)
        assertThat(player.playWhenReady).isFalse()
        app.press(KEYCODE_CHANNEL_DOWN)
        app.waitFor("the next channel") { player.isPlaying }
        assertThat(settings.lastChannelId).isEqualTo(2)
    }

    @Test
    fun `back from multiview keeps the stream selected after opening the player`() {
        openGuide()
        openFullScreen()
        app.press(KEYCODE_CHANNEL_DOWN)
        app.waitFor("the second channel") { settings.lastChannelId == 2L && player.isPlaying && "/2" in server.paths }
        app.press(KEYCODE_DPAD_CENTER)
        app.tap("Multiview")
        app.waitFor("the tile") { !player.isPlaying && shows("Quay") }
        app.press(KEYCODE_BACK)
        app.waitFor("the player again") { player.isPlaying }
        assertThat(settings.lastChannelId).isEqualTo(2)
        assertThat(server.paths.last()).isEqualTo("/2")
    }

    @Test
    fun `a channel pauses for a call and goes on after it`() {
        openGuide()
        openFullScreen()
        androidSays(AUDIOFOCUS_LOSS_TRANSIENT)
        assertThat(player.playWhenReady).isFalse()
        androidSays(AUDIOFOCUS_GAIN)
        assertThat(player.playWhenReady).isTrue()
        assertThat(player.volume).isEqualTo(1f)
    }

    @Test
    fun `a call covering the activity does not leave the channel paused on return`() {
        openGuide()
        openFullScreen()
        androidSays(AUDIOFOCUS_LOSS_TRANSIENT)
        assertThat(player.playWhenReady).isFalse()
        app.leave()
        app.waitFor("the interrupted connection to close") { server.open.get() == 0 }

        androidSays(AUDIOFOCUS_GAIN)
        app.comeBack()
        app.waitFor("the interrupted channel to resume") { player.isPlaying && server.open.get() == 1 }
        assertThat(player.volume).isEqualTo(1f)
    }

    @Test
    fun `while the picture is on a television, nothing here asks for the sound`() = ServerSocket(0).use { television ->
        settings.setGuidePreviewSound(true)
        // It takes the call and says nothing.
        val device = CastDevice("Television", "127.0.0.1", television.localPort)
        graph.castManager.cast(device, CastRequest("http://127.0.0.1:9/film", "A film", "OpenTV", live = false))
        driver = AppDriver(remote = true)
        app.waitFor("the guide") { "Harbour" in app.focused }
        app.settle()
        assertThat(server.paths).isEmpty()

        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("the channel's turn") { (graph.castManager.state.value as? CastState.Connecting)?.title == "Harbour" }
        app.settle()
        assertThat(android.lastAudioFocusRequest).isNull()

        backToGuide()
        graph.castManager.stop()
        app.waitFor("the preview, now that it is over") { player.isPlaying }
        assertThat(android.lastAudioFocusRequest).isNotNull()
    }

    @Test
    fun `closing the app gives the sound back`() {
        openGuide()
        openFullScreen()
        app.close()
        driver = null
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()
    }
}
