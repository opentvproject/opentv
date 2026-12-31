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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveToolbarTest {
    // Android sets the input mode before creating the activity.
    @get:Rule(order = 0) val remote: ExternalResource = object : ExternalResource() {
        override fun before() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        override fun after() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }
    @get:Rule(order = 1) val screen = ComposeScreen()
    private val focus = FocusRequester()
    private var pressed = ""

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
        val initial = screen.texts()
        assertThat(initial).contains("Pause")
        assertThat(initial.size).isLessThan(crowded.size)
        val hidden = crowded.last()
        assertThat(initial).doesNotContain(hidden)
        assertThat(screen.hasButton(hidden)).isTrue()
        val density = screen.activity.resources.displayMetrics.density
        assertThat(screen.boundsOf(hidden).width).isEqualTo(44f * density)
        for (label in crowded.drop(1)) {
            screen.key(KEYCODE_DPAD_RIGHT)
            assertThat(screen.texts()).contains(label)
        }
        screen.key(KEYCODE_DPAD_LEFT)
        screen.key(KEYCODE_DPAD_CENTER)
        assertThat(pressed).isEqualTo("Multiview")
    }

    @Test
    @Config(qualifiers = "w700dp-h400dp-land-xhdpi")
    fun `a row with room for only the focused name scrolls to the last action`() {
        show(crowded, television = true)
        assertThat(screen.texts()).containsExactly("Pause")
        for (label in crowded.drop(1)) {
            screen.key(KEYCODE_DPAD_RIGHT)
            assertThat(screen.texts()).containsExactly(label)
        }
        screen.key(KEYCODE_DPAD_CENTER)
        assertThat(pressed).isEqualTo(crowded.last())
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
