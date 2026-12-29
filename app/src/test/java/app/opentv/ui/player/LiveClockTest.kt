/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.view.ViewGroup
import android.widget.TextClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.descendants
import app.opentv.core.AppSettings
import app.opentv.core.AppSettings.LiveClock
import app.opentv.testing.ComposeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-mdpi")
class LiveClockTest {
    @get:Rule val screen = ComposeScreen()
    private val settings get() = AppSettings.get(screen.activity)
    private val root get() = screen.activity.window.decorView as ViewGroup
    private val clock get() = root.descendants.filterIsInstance<TextClock>().singleOrNull()

    @After
    fun reset() {
        settings.setLiveClock(LiveClock.OFF)
    }

    private fun show(stats: Boolean = false, back: Boolean = false, direction: LayoutDirection = LayoutDirection.Ltr) {
        screen.show {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.fillMaxSize()) { LiveClockOverlay(settings, back, stats) }
            }
        }
    }

    private fun x(): Int {
        val location = IntArray(2)
        checkNotNull(clock).getLocationInWindow(location)
        return location[0]
    }

    @Test
    fun `clock is optional, saves the chosen corner and leaves room for Back`() {
        show()
        assertThat(clock).isNull()
        settings.setLiveClock(LiveClock.TOP_LEFT)
        screen.settle()
        val left = x()
        assertThat(left).isLessThan(root.width / 2)
        show(back = true)
        assertThat(x() - left).isAtLeast(48)
        settings.setLiveClock(LiveClock.TOP_RIGHT)
        screen.settle()
        assertThat(x()).isGreaterThan(root.width / 2)
        assertThat(settings.rawPreferences()["live_clock"]).isEqualTo("TOP_RIGHT")
        settings.setLiveClock(LiveClock.OFF)
        screen.settle()
        assertThat(clock).isNull()
    }

    @Test
    fun `live TV keeps the selected physical corner in a right to left layout`() {
        settings.setLiveClock(LiveClock.TOP_LEFT)
        show(back = true, direction = LayoutDirection.Rtl)
        assertThat(x()).isLessThan(root.width / 2)
    }

    @Test
    fun `the clock makes way for stats in the same corner only`() {
        settings.setLiveClock(LiveClock.TOP_LEFT)
        show(stats = true)
        assertThat(clock).isNull()
        settings.setLiveClock(LiveClock.TOP_RIGHT)
        screen.settle()
        assertThat(clock).isNotNull()
    }
}
