/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import app.opentv.data.model.Channel
import app.opentv.testing.ComposeScreen
import app.opentv.ui.channels.ChannelList
import app.opentv.ui.channels.GuideGrid
import app.opentv.ui.theme.OpenTvTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class GuideSelectTest {
    @get:Rule val screen = ComposeScreen()
    private val actions = mutableListOf<String>()
    private var focused = ""

    private fun show(grid: Boolean) {
        val rows = listOf("One", "Two").mapIndexed { i, name ->
            val channel = Channel(
                id = i + 1L, sourceId = 1, streamId = name, name = name, categoryId = null, logoUrl = null,
                epgChannelId = null, number = i + 1, streamUrl = "http://127.0.0.1:9/$i",
            )
            ChannelsViewModel.Row(channel, listOf(channel), null, null, emptyList())
        }
        val watch: (ChannelsViewModel.Row) -> Unit = { actions += "watch " + it.primary.name }
        val tap: (ChannelsViewModel.Row) -> Unit = { actions += "tap " + it.primary.name }
        val menu: (ChannelsViewModel.Row) -> Unit = { actions += "menu " + it.primary.name }
        val focus: (ChannelsViewModel.Row) -> Unit = { focused = it.primary.name }
        screen.show {
            OpenTvTheme {
                if (grid) {
                    GuideGrid(
                        rows, windowStartMillis = 0L, nowMillis = 0L, selectedKey = null,
                        focusRequestKey = rows.first().key, focusRequestId = 1,
                        onSelectRow = watch, onTapRow = tap, onOpenRowOptions = menu,
                        onRowOptionsRelease = {}, onFocusRow = focus, showIndicators = false,
                    )
                } else {
                    ChannelList(
                        rows, nowMillis = 0L, selectedKey = null,
                        focusRequestKey = rows.first().key, focusRequestId = 1,
                        onSelectRow = watch, onTapRow = tap, onOpenRowOptions = menu,
                        onRowOptionsRelease = {}, onFocusRow = focus, showIndicators = false,
                    )
                }
            }
        }
        screen.until("first row focused") { focused == "One" }
        screen.settle()
    }

    private fun press(key: Int, duration: Long = 15) {
        val at = SystemClock.uptimeMillis()
        screen.activity.dispatchKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, key, 0))
        screen.activity.dispatchKeyEvent(KeyEvent(at, at + duration, KeyEvent.ACTION_UP, key, 0))
    }

    private fun quickSelection(grid: Boolean) {
        show(grid)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertThat(focused).isEqualTo("Two")
        // OK can arrive before the next frame has drawn the new highlight.
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        screen.settle()
        assertThat(actions).containsExactly("watch Two")
    }

    @Test fun quickSelectionInGrid() = quickSelection(true)
    @Test fun quickSelectionInList() = quickSelection(false)

    @Test fun newRowHandlesAQueuedHoldBeforeItDraws() {
        show(true)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER, duration = 600)
        screen.settle()
        assertThat(actions).containsExactly("menu Two")
    }
}
