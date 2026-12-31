/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.core.AppSettings
import app.opentv.core.LiveTool
import app.opentv.core.LiveToolbarOrder
import app.opentv.testing.ComposeScreen
import app.opentv.ui.settings.LiveToolbarEditor
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-mdpi")
class LiveToolbarEditorTest {
    @get:Rule val screen = ComposeScreen()
    private val settings get() = AppSettings.get(screen.activity)

    private lateinit var modeAsBefore: AppSettings.AppMode

    @Before
    fun remember() { modeAsBefore = settings.appMode.value }

    @After
    fun reset() {
        settings.setLiveToolbar(LiveToolbarOrder.DEFAULT)
        settings.setAppMode(modeAsBefore)
    }

    @Test
    fun `move hide and reset keep the label and the saved order together`() {
        screen.show { LiveToolbarEditor {} }
        screen.press("5. Info")
        repeat(4) { screen.key(KeyEvent.KEYCODE_DPAD_UP) }
        assertThat(settings.liveToolbar.value).isEqualTo(LiveToolbarOrder.DEFAULT)
        screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(settings.liveToolbar.value.order.first()).isEqualTo(LiveTool.INFO)
        screen.key(KeyEvent.KEYCODE_MENU)
        screen.press("Hide")
        assertThat(screen.texts()).contains("1. Info · Hidden")
        val saved = LiveToolbarOrder.decode(settings.rawPreferences()["live_toolbar"] as String)
        assertThat(saved.order.first()).isEqualTo(LiveTool.INFO)
        assertThat(saved.hidden).containsExactly(LiveTool.INFO)
        screen.press("Reset")
        assertThat(screen.texts()).contains("5. Info")
        assertThat(settings.liveToolbar.value).isEqualTo(LiveToolbarOrder.DEFAULT)
    }

    @Test
    fun `with a remote the page opens on the first button and not on Reset`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        try {
            screen.show { LiveToolbarEditor {} }
            screen.until("the highlight") { screen.highlighted() == listOf("1. Rewind") }
        } finally {
            InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        }
    }

    @Test
    fun `a finger puts a button where it touches next, and isn't told about a remote`() {
        settings.setAppMode(AppSettings.AppMode.PHONE)
        screen.show { LiveToolbarEditor {} }
        assertThat(screen.texts().filter { "OK" in it }).isEmpty()
        screen.press("5. Info")
        screen.press("2. Pause")
        screen.press("Save")
        assertThat(settings.liveToolbar.value.order.take(3)).containsExactly(LiveTool.REWIND, LiveTool.INFO, LiveTool.PLAY_PAUSE).inOrder()
        settings.setAppMode(AppSettings.AppMode.TV)
        screen.until("the words about the keys") { screen.texts().any { "OK" in it } }
    }

    @Test
    fun `Back cancels a pending move without leaving the editor`() {
        screen.show { LiveToolbarEditor { error("Unexpected exit") } }
        screen.press("5. Info")
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertThat(screen.texts()).contains("↕  6. Info")
        screen.key(KeyEvent.KEYCODE_BACK)
        assertThat(screen.texts()).contains("5. Info")
        assertThat(settings.liveToolbar.value).isEqualTo(LiveToolbarOrder.DEFAULT)
    }
}
