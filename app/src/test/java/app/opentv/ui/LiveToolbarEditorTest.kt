/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.view.KeyEvent
import app.opentv.core.AppSettings
import app.opentv.core.LiveTool
import app.opentv.core.LiveToolbarOrder
import app.opentv.testing.ComposeScreen
import app.opentv.ui.settings.LiveToolbarEditor
import com.google.common.truth.Truth.assertThat
import org.junit.After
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

    @After
    fun reset() = settings.setLiveToolbar(LiveToolbarOrder.DEFAULT)

    @Test
    fun `move hide and reset keep the label and the saved order together`() {
        screen.show { LiveToolbarEditor(settings) {} }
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
    fun `Back cancels a pending move without leaving the editor`() {
        screen.show { LiveToolbarEditor(settings) { error("Unexpected exit") } }
        screen.press("5. Info")
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertThat(screen.texts()).contains("↕  6. Info")
        screen.key(KeyEvent.KEYCODE_BACK)
        assertThat(screen.texts()).contains("5. Info")
        assertThat(settings.liveToolbar.value).isEqualTo(LiveToolbarOrder.DEFAULT)
    }
}
