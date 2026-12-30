/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
import android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_REWIND
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.core.ServiceLocator
import app.opentv.radio.FakeStation
import app.opentv.testing.ComposeScreen
import app.opentv.ui.vod.VodPlayerScreen
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Many remotes have buttons for play, pause and winding. They are for films as much as for channels. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w891dp-h411dp-land")
class RemoteButtonsInFilmsTest {
    @get:Rule val screen = ComposeScreen()
    private val server = FakeStation()

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        FakeStation.addDecoder()
        // With a remote in the hand the buttons on screen have the highlight, which they never do for a finger.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        open("vod:1:1")
    }

    private fun open(mediaKey: String) {
        screen.show {
            VodPlayerScreen(
                mediaKey = mediaKey, streamUrl = "${server.url}/film", title = "A film", userAgent = "test",
                onPlayNext = { _, _, _ -> }, onBack = {},
            )
        }
        // It says so in words once the remote is on it. The film itself may take longer.
        screen.until("the buttons") { "Pause" in screen.texts() }
    }

    @After
    fun tearDown() {
        screen.show {}
        server.close()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ServiceLocator.resetForTests()
    }

    private fun assertPaused(paused: Boolean) {
        assertThat(screen.hasButton("Play")).isEqualTo(paused)
        assertThat(screen.hasButton("Pause")).isEqualTo(!paused)
    }

    @Test
    fun `play and pause do what they say`() {
        screen.key(KEYCODE_MEDIA_PLAY_PAUSE)
        assertPaused(true)
        screen.key(KEYCODE_MEDIA_PLAY_PAUSE)
        assertPaused(false)
        screen.key(KEYCODE_MEDIA_PLAY)
        assertPaused(false)
        repeat(2) {
            screen.key(KEYCODE_MEDIA_PAUSE)
            assertPaused(true)
        }
        screen.key(KEYCODE_MEDIA_PLAY)
        assertPaused(false)
    }

    /** Before a film begins it is looked up where it was left, which takes a while on a box that is busy. */
    @Test
    fun `a pause counts even if the film has yet to begin`() {
        screen.show {}
        screen.until("the first film's end") { server.open.get() == 0 }
        val database = ServiceLocator.get(ApplicationProvider.getApplicationContext()).database
        val done = CountDownLatch(1)
        // It answers on a few threads, and all of them have something else to do now.
        repeat(100) { database.queryExecutor.execute { done.await() } }
        try {
            open("vod:1:2")
            screen.key(KEYCODE_MEDIA_PAUSE)
            assertPaused(true)
            assertThat(server.open.get()).isEqualTo(0)
        } finally {
            done.countDown()
        }
        screen.until("the film") { server.open.get() == 1 }
        screen.settle()
        assertPaused(true)
        screen.key(KEYCODE_MEDIA_PLAY)
        assertPaused(false)
    }

    @Test
    fun `they work while the player's own buttons are hidden`() {
        screen.touchPicture()
        screen.until("a clear picture") { !screen.hasButton("Pause") }
        screen.key(KEYCODE_MEDIA_PLAY_PAUSE)
        assertPaused(true)
    }

    @Test
    fun `rewind and fast forward are for the film`() {
        assertThat(screen.key(KEYCODE_MEDIA_REWIND)).isTrue()
        assertThat(screen.key(KEYCODE_MEDIA_FAST_FORWARD)).isTrue()
        assertPaused(false)
    }
}
