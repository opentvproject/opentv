/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.media.AudioManager
import android.media.AudioManager.AUDIOFOCUS_GAIN
import android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
import android.media.tv.TvView
import android.view.ViewGroup
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.R
import app.opentv.core.AppSettings.AppMode
import app.opentv.core.LiveTool
import app.opentv.core.LiveToolbarOrder
import app.opentv.core.PipState
import app.opentv.core.ServiceLocator
import app.opentv.data.antenna.ANTENNA_ID
import app.opentv.data.antenna.Antenna
import app.opentv.testing.ComposeScreen
import app.opentv.testing.FakeTvTuner
import app.opentv.testing.FakeTvTuner.Station
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The player with a channel of the TV's own tuner (issue #223), which has far fewer buttons than a stream. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TunerPlayerTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val android = shadowOf(context.getSystemService(AudioManager::class.java))
    private lateinit var tuner: FakeTvTuner
    private val graph get() = ServiceLocator.get(context)

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        graph.settings.setAppMode(AppMode.TV)
        tuner = FakeTvTuner(context).apply { stations = listOf(Station(5, "7", "Harbour")) }
    }

    @After
    fun tearDown() {
        screen.show {}
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ServiceLocator.resetForTests()
    }

    private fun word(id: Int) = context.getString(id)

    private fun open(then: () -> Unit = {}) {
        val channel = runBlocking {
            Antenna.refresh(context, graph.database)
            graph.database.channels().forSource(ANTENNA_ID).single()
        }
        then()
        screen.show { PlayerScreen(channelId = channel.id, onOpenStation = {}, onBack = {}) }
        screen.until("the tuner's channel instead of a stream") { !PipState.isPlaying }
        repeat(3) { screen.settle() }
        if (screen.highlighted().isEmpty()) screen.key(KEYCODE_DPAD_CENTER)
        screen.until("the buttons") { screen.highlighted().isNotEmpty() }
    }

    @Test
    fun `the remote starts on the first button, although there is no Pause`() {
        open()
        assertThat(screen.hasButton(word(R.string.player_pause))).isFalse()
        assertThat(screen.hasButton(word(R.string.player_record))).isFalse()
        assertThat(screen.hasButton(word(R.string.cast_title))).isFalse()
        assertThat(screen.highlighted()).contains(word(R.string.player_info))
        screen.key(KEYCODE_DPAD_RIGHT)
        assertThat(screen.highlighted()).doesNotContain(word(R.string.player_info))
        screen.key(KEYCODE_DPAD_LEFT)
        assertThat(screen.highlighted()).contains(word(R.string.player_info))
    }

    /** What the tuner has been told about how loud it may be. */
    private fun loudness(): Float {
        val views = (screen.activity.window.decorView as ViewGroup).descendants
        return ReflectionHelpers.getField(views.filterIsInstance<TvView>().single(), "mStreamVolume")
    }

    @Test
    fun `the music of another app stops for it, and it is silent while that app has the sound`() {
        assertThat(android.lastAudioFocusRequest).isNull()
        open()
        val asked = android.lastAudioFocusRequest
        assertThat(asked.audioFocusRequest.focusGain).isEqualTo(AUDIOFOCUS_GAIN)
        assertThat(loudness()).isEqualTo(1f)

        asked.listener.onAudioFocusChange(AUDIOFOCUS_LOSS_TRANSIENT)
        screen.settle()
        assertThat(loudness()).isEqualTo(0f)
        asked.listener.onAudioFocusChange(AUDIOFOCUS_GAIN)
        screen.settle()
        assertThat(loudness()).isEqualTo(1f)

        assertThat(android.lastAbandonedAudioFocusRequest).isNull()
        screen.show {}
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()
    }

    @Test
    fun `a channel that isn't there says so, and leaves other apps their sound`() {
        open(then = { tuner.plug(false) })
        screen.until("the reason") { word(R.string.tuner_gone) in screen.texts() }
        assertThat(android.lastAbandonedAudioFocusRequest).isNotNull()
    }

    @Test
    fun `with every button hidden that can be, those of the tuner are there all the same`() {
        graph.settings.setLiveToolbar(LiveTool.entries.fold(LiveToolbarOrder.DEFAULT) { bar, tool -> bar.toggle(tool) })
        open()
        assertWithMessage("a button for the remote to be on").that(screen.highlighted()).isNotEmpty()
        assertThat(screen.hasButton(word(R.string.player_info))).isTrue()
    }
}
