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
import android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
import android.os.PowerManager
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_CHANNEL_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
import androidx.test.core.app.ApplicationProvider
import app.opentv.MainActivity
import app.opentv.core.AppSettings
import app.opentv.core.PipState
import app.opentv.core.PlayRequests
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.radio.FakeStation
import app.opentv.testing.AppDriver
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** What becomes of a channel when nobody can see it any more: after Home, in standby, with its small window closed (#305). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class OutOfSightTest {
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
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
        settings.lastChannelId = 0
        val database = graph.database
        database.sources().insert(Source(id = 1, name = "Test", kind = SourceKind.M3U, url = server.url))
        database.categories().upsertAll(listOf(Category("b", 1, "Bulletins", StreamKind.LIVE)))
        database.channels().upsertAll(listOf(channel(1, "Harbour"), channel(2, "Quay")))
    }

    @After
    fun tearDown() {
        driver?.close()
        PipState.setInPip(false)
        graph.livePlaybackSession.controller.release()
        server.close()
        settings.setAppMode(modeAsBefore)
        settings.setLivePauseEnabled(false)
        settings.lastChannelId = 0
        ServiceLocator.resetForTests()
    }

    private fun channel(id: Long, name: String) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = "b", logoUrl = null,
        epgChannelId = null, number = id.toInt(), streamUrl = "${server.url}/$id", sortIndex = id.toInt(),
    )

    private fun shows(what: String) = app.words.any { what in it }

    private fun watchOnTelevision() {
        settings.setAppMode(AppSettings.AppMode.TV)
        driver = AppDriver(remote = true)
        app.waitFor("the preview") { "Harbour" in app.focused && player.isPlaying }
        app.press(KEYCODE_DPAD_CENTER)
        app.waitFor("full screen") { !shows("Quay") && player.isPlaying }
        app.settle()
    }

    private fun watchOnPhone() {
        settings.setAppMode(AppSettings.AppMode.PHONE)
        driver = AppDriver(remote = false)
        app.waitFor("the list") { shows("Harbour") }
        app.tap("Harbour")
        app.waitFor("full screen") { !shows("Quay") && player.isPlaying }
        app.settle()
    }

    /**
     * Whether the channel is meant to play. The pretend sound output swallows whatever has come, even while it is paused,
     * and after that the player waits for more.
     */
    private val plays get() = player.playWhenReady && player.mediaItemCount > 0

    private fun assertNothingPlays() {
        app.settle(1_000)
        assertThat(plays).isFalse()
    }

    /** Nor does the provider count it any more. */
    private fun assertLetGo() {
        assertNothingPlays()
        app.waitFor("the line to be free") { server.open.get() == 0 }
    }

    @Test
    fun `on a television a channel stops when nobody can see it, and is on again when somebody can`() {
        watchOnTelevision()
        app.leave()
        assertLetGo()
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()
        assertThat(server.paths).containsExactly("/1")

        app.comeBack()
        app.waitFor("the channel again") { player.isPlaying }
        assertThat(server.paths).containsExactly("/1", "/1")
        assertThat(server.mostOpen.get()).isEqualTo(1)
    }

    @Test
    fun `so it does on a television with the layout for phones`() {
        shadowOf(context.packageManager).setSystemFeature("android.software.leanback", true)
        settings.setAppMode(AppSettings.AppMode.PHONE)
        driver = AppDriver(remote = true)
        app.waitFor("the list") { shows("Harbour") }
        app.tap("Harbour")
        app.waitFor("full screen") { player.isPlaying && !shows("Quay") }
        app.leave()
        assertLetGo()
        app.comeBack()
        app.waitFor("the channel again") { player.isPlaying }
    }

    @Test
    fun `a channel that the viewer was on the way to only starts when they are back`() {
        watchOnTelevision()
        app.press(KEYCODE_CHANNEL_DOWN, settleMillis = 20)
        app.leave()
        assertLetGo()
        app.comeBack()
        app.waitFor("the next channel") { player.isPlaying && "/2" in server.paths }
        assertThat(settings.lastChannelId).isEqualTo(2)
        assertThat(server.open.get()).isEqualTo(1)
    }

    /** A playlist with a new address for it every day is fetched at night, too. */
    /** A reminder's countdown leads to its channel all the same, and nobody would know where the sound comes from. */
    @Test
    fun `so does one that is put on while nobody is there`() {
        settings.setAppMode(AppSettings.AppMode.TV)
        driver = AppDriver(remote = true)
        app.waitFor("the preview") { "Harbour" in app.focused && player.isPlaying }
        app.leave()
        PlayRequests.request(2)
        app.settle(3_000)
        assertLetGo()
        assertThat(server.paths).doesNotContain("/2")
        app.comeBack()
        app.waitFor("its channel") { player.isPlaying && server.paths.lastOrNull() == "/2" }
        assertThat(server.mostOpen.get()).isEqualTo(1)
    }

    @Test
    fun `the next morning it is on again from where it is by then`() {
        watchOnTelevision()
        app.leave()
        assertLetGo()
        runBlocking { graph.database.channels().run { upsertAll(listOf(byId(1)!!.copy(streamUrl = "${server.url}/today"))) } }
        app.comeBack()
        app.waitFor("the channel again") { player.isPlaying }
        assertThat(server.paths).containsExactly("/1", "/today").inOrder()
    }

    @Test
    fun `a paused channel is still paused when the viewer comes back`() {
        watchOnTelevision()
        app.press(KEYCODE_MEDIA_PLAY_PAUSE)
        assertThat(player.playWhenReady).isFalse()
        app.leave()
        assertNothingPlays()
        app.comeBack()
        assertNothingPlays()
        assertThat(server.paths).containsExactly("/1")

        app.press(KEYCODE_MEDIA_PLAY_PAUSE)
        assertThat(plays).isTrue()
    }

    @Test
    fun `it isn't kept paused for ever`() {
        watchOnTelevision()
        app.press(KEYCODE_MEDIA_PLAY_PAUSE)
        app.leave()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(settings.timeshiftMinutes.value + 1L))
        assertLetGo()
        app.comeBack()
        app.waitFor("the channel, live") { player.isPlaying }
        assertThat(server.paths).containsExactly("/1", "/1")
    }

    /** The buffer for live pause can't do anything with a radio station's stream. */
    @Test
    fun `when live pause fails, the channel doesn't start by itself in an empty room`() {
        settings.setLivePauseEnabled(true)
        watchOnTelevision()
        app.press(KEYCODE_MEDIA_PLAY_PAUSE, settleMillis = 20)
        app.leave()
        app.waitFor("the channel itself, standing still") { server.paths.size > 2 || player.mediaItemCount > 0 }
        assertNothingPlays()
        app.comeBack()
        assertNothingPlays()
    }

    @Test
    fun `sound that is given back while nobody is there waits for the viewer`() {
        watchOnTelevision()
        android.lastAudioFocusRequest.listener.onAudioFocusChange(AUDIOFOCUS_LOSS_TRANSIENT)
        app.leave()
        android.lastAudioFocusRequest.listener.onAudioFocusChange(AUDIOFOCUS_GAIN)
        assertNothingPlays()
        app.comeBack()
        app.waitFor("it to go on") { plays }
        assertThat(server.paths).containsExactly("/1")
    }

    @Test
    fun `a channel behind the PIN stays there`() {
        settings.setPin("1234")
        val locked = listOf(channel(1, "Harbour"))
        settings.setChannelsLocked(locked, locked = true)
        try {
            settings.setAppMode(AppSettings.AppMode.TV)
            driver = AppDriver(remote = true)
            app.waitFor("the guide") { "Harbour" in app.focused }
            app.press(KEYCODE_DPAD_CENTER)
            app.waitFor("the PIN pad") { shows("PIN") }
            app.leave()
            app.comeBack()
            assertThat(shows("PIN")).isTrue()
            assertThat(server.paths).isEmpty()
        } finally {
            settings.setChannelsLocked(locked, locked = false)
            settings.clearPin()
        }
    }

    private fun reminder(channel: Long) = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLAY_CHANNEL, channel)

    @Test
    fun `a reminder that brings the viewer back leads to its channel`() {
        watchOnTelevision()
        app.leave()
        assertLetGo()
        app.comeBack(with = reminder(2))
        app.waitFor("the channel of the reminder") { settings.lastChannelId == 2L && "/2" in server.paths && player.isPlaying }
        app.settle(1_000)
        assertThat(server.open.get()).isEqualTo(1)
        assertThat(server.mostOpen.get()).isEqualTo(1)
    }

    @Test
    fun `one for a channel that is gone leads to the one from before`() {
        watchOnTelevision()
        app.leave()
        assertLetGo()
        app.comeBack(with = reminder(999))
        app.waitFor("the channel from before") { player.isPlaying && server.open.get() == 1 }
        app.settle(1_000)
        assertThat(player.isPlaying).isTrue()
        assertThat(settings.lastChannelId).isEqualTo(1)
        assertThat(server.paths).containsExactly("/1", "/1").inOrder()
    }

    @Test
    fun `so does one for a channel behind the PIN, unless the viewer gives it`() {
        runBlocking {
            graph.database.categories().upsertAll(listOf(Category("n", 1, "Late Night", StreamKind.LIVE)))
            graph.database.channels().upsertAll(listOf(channel(3, "Midnight").copy(categoryId = "n")))
        }
        settings.setPin("1234")
        settings.setHiddenCategories(setOf("name:late night"))
        settings.setHiddenUnlocked(false)
        try {
            watchOnTelevision()
            app.leave()
            assertLetGo()
            app.comeBack(with = reminder(3))
            app.waitFor("the question") { shows("Enter PIN") }
            app.press(KEYCODE_BACK)
            app.waitFor("the channel from before") { !shows("Enter PIN") && player.isPlaying && server.open.get() == 1 }
            assertThat(settings.lastChannelId).isEqualTo(1)
            assertThat("/3" in server.paths).isFalse()
        } finally {
            settings.setHiddenCategories(emptySet())
            settings.clearPin()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    fun `on a phone it can go on being listened to`() {
        watchOnPhone()
        app.leave()
        app.settle(1_000)
        assertThat(plays).isTrue()
        app.comeBack()
        assertThat(server.paths).containsExactly("/1")
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    fun `closing the small window turns it off on a phone too`() {
        watchOnPhone()
        PipState.setInPip(true)
        app.leave()
        PipState.setInPip(false)
        assertLetGo()
        app.comeBack()
        app.waitFor("the channel again") { player.isPlaying }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    fun `a small window is still there when only the screen is off`() {
        watchOnPhone()
        PipState.setInPip(true)
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        app.leave()
        app.settle(1_000)
        assertThat(plays).isTrue()
    }
}
