/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.view.KeyEvent
import android.view.KeyEvent.ACTION_DOWN
import android.view.KeyEvent.ACTION_UP
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.testing.ComposeScreen
import app.opentv.ui.player.PinPad
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** With "hold OK" set to another channel, the PIN pad of a locked one opens while OK is still held down. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class FreshPressTest {
    @get:Rule val screen = ComposeScreen()

    @Before fun aRemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    @After fun aFinger() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)

    private fun send(action: Int, repeat: Int = 0) {
        screen.activity.dispatchKeyEvent(KeyEvent(0, 0, action, KEYCODE_DPAD_CENTER, repeat))
        screen.settle()
    }

    private fun digits() = screen.texts().single { "○" in it || "●" in it }.count { it == '●' }

    @Test fun `the PIN pad takes no digit from the press that led to it`() {
        screen.show { PinPad("Quay is locked", null, onSubmit = { false }, onCancel = {}) }
        assertThat(screen.highlighted()).containsExactly("1")
        send(ACTION_DOWN, repeat = 7)
        send(ACTION_UP)
        assertThat(digits()).isEqualTo(0)

        screen.key(KEYCODE_DPAD_CENTER)
        screen.key(KEYCODE_DPAD_RIGHT)
        screen.key(KEYCODE_DPAD_CENTER)
        assertThat(digits()).isEqualTo(2)
    }
}
