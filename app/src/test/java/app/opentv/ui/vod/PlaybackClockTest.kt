/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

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
import app.opentv.core.AppSettings.VodClock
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
class PlaybackClockTest {
    @get:Rule val screen = ComposeScreen()
    private val settings get() = AppSettings.get(screen.activity)
    private val root get() = screen.activity.window.decorView as ViewGroup
    private val clock get() = root.descendants.filterIsInstance<TextClock>().singleOrNull()

    @After
    fun reset() {
        settings.setVodClock(VodClock.OFF)
    }

    private fun show(key: String, back: Boolean = false, direction: LayoutDirection = LayoutDirection.Ltr) {
        screen.show {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.fillMaxSize()) { PlaybackClock(settings, key, back) }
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
        show("movie:1")
        assertThat(clock).isNull()
        settings.setVodClock(VodClock.TOP_LEFT)
        screen.settle()
        val left = x()
        assertThat(left).isLessThan(root.width / 2)
        show("movie:1", back = true)
        assertThat(x() - left).isAtLeast(48)
        settings.setVodClock(VodClock.TOP_RIGHT)
        screen.settle()
        assertThat(x()).isGreaterThan(root.width / 2)
        assertThat(settings.rawPreferences()["vod_clock"]).isEqualTo("TOP_RIGHT")
        settings.setVodClock(VodClock.OFF)
        screen.settle()
        assertThat(clock).isNull()
    }

    @Test
    fun `an episode keeps the selected physical corner in a right to left layout`() {
        settings.setVodClock(VodClock.TOP_LEFT)
        show("ep:2", back = true, direction = LayoutDirection.Rtl)
        assertThat(x()).isLessThan(root.width / 2)
    }

    @Test
    fun `other content sharing this player has no clock`() {
        settings.setVodClock(VodClock.TOP_RIGHT)
        for (key in listOf("rec:1", "catchup:1", "stremio:tv:1")) {
            show(key)
            assertThat(clock).isNull()
        }
    }
}
