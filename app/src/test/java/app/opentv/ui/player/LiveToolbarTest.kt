/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.focus.FocusRequester
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveToolbarTest {
    @get:Rule val screen = ComposeScreen()
    private val focus = FocusRequester()
    private var pressed = ""

    @After
    fun resetTouchMode() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    private fun show(labels: List<String>, television: Boolean) {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(!television)
        val chips = labels.mapIndexed { index, label ->
            ChipSpec(Icons.Filled.Info, label, selected = false, focus = index == 0) { pressed = label }
        }
        screen.show { LiveToolbar(chips, focus, rememberScrollState(), television) }
        if (television) focus.requestFocus()
        screen.settle()
    }

    private val crowded = listOf(
        "Pause", "Info", "Channels", "Number", "Favourite", "Subtitles", "Audio", "Quality",
        "Aspect ratio", "Statistics", "Record", "Multiview", "Picture in picture",
    )

    @Test
    fun `TV keeps full size buttons and moves the label with the remote`() {
        show(crowded, television = true)
        assertThat(screen.texts()).containsExactly("Pause")
        assertThat(screen.hasButton("Info")).isTrue()
        val density = screen.activity.resources.displayMetrics.density
        assertThat(screen.boundsOf("Info").width).isAtLeast(52f * density)
        for (label in crowded.drop(1)) {
            screen.key(KEYCODE_DPAD_RIGHT)
            assertThat(screen.texts()).containsExactly(label)
        }
        screen.key(KEYCODE_DPAD_LEFT)
        screen.key(KEYCODE_DPAD_CENTER)
        assertThat(pressed).isEqualTo("Multiview")
    }

    @Test
    fun `all labels stay visible when they fit on TV`() {
        show(crowded.take(3), television = true)
        assertThat(screen.texts()).containsExactlyElementsIn(crowded.take(3))
    }

    @Test
    fun `a touch user still sees labels without focusing each button`() {
        show(crowded, television = false)
        assertThat(screen.texts()).containsAtLeast("Pause", "Info", "Channels")
    }
}
