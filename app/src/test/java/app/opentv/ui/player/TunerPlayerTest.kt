/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.content.Context
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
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
import app.opentv.data.antenna.TerrestrialChannel
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The player with a channel of the TV's own tuner (issue #223), which has far fewer buttons than a stream. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TunerPlayerTest {
    @get:Rule val screen = ComposeScreen()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = ServiceLocator.get(context)

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        graph.settings.setAppMode(AppMode.TV)
    }

    @After
    fun tearDown() {
        screen.show {}
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ServiceLocator.resetForTests()
    }

    private fun word(id: Int) = context.getString(id)

    private fun open() {
        val channel = runBlocking {
            Antenna.replace(graph.database, listOf(TerrestrialChannel(5, "box/tuner", "7", "Harbour")), emptyList(), "TV tuner")
            graph.database.channels().forSource(ANTENNA_ID).single()
        }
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

    @Test
    fun `with every button hidden that can be, those of the tuner are there all the same`() {
        graph.settings.setLiveToolbar(LiveTool.entries.fold(LiveToolbarOrder.DEFAULT) { bar, tool -> bar.toggle(tool) })
        open()
        assertWithMessage("a button for the remote to be on").that(screen.highlighted()).isNotEmpty()
        assertThat(screen.hasButton(word(R.string.player_info))).isTrue()
    }
}
