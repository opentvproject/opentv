/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.mutableStateOf
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.testing.ComposeScreen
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
class GuideProgrammeFocusTest {
    @get:Rule val screen = ComposeScreen()

    private fun press(key: Int) {
        val at = SystemClock.uptimeMillis()
        screen.activity.dispatchKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, key, 0))
        screen.activity.dispatchKeyEvent(KeyEvent(at, at + 15, KeyEvent.ACTION_UP, key, 0))
        screen.settle()
    }

    @Test fun movingTheWindowAndDroppingAnExpiredShowKeepsTheFocusedProgramme() {
        val channel = Channel(
            id = 1, sourceId = 1, streamId = "one", name = "One", categoryId = null, logoUrl = null,
            epgChannelId = "one", number = 1, streamUrl = "http://127.0.0.1:9/one",
        )
        val slot = 30 * 60_000L
        val shows = List(5) { i ->
            Programme(
                id = i + 1L, feedId = 1, epgChannelId = "one",
                startUtcMillis = i * slot, endUtcMillis = (i + 1) * slot, title = "Show $i",
            )
        }
        val start = mutableStateOf(0L)
        val schedule = mutableStateOf(shows)
        var focused = ""
        var opened = ""
        screen.show {
            OpenTvTheme {
                val row = ChannelsViewModel.Row(channel, listOf(channel), null, null, schedule.value)
                GuideGrid(
                    listOf(row), windowStartMillis = start.value, nowMillis = start.value, selectedKey = null,
                    focusRequestKey = row.key, focusRequestId = 1, showIndicators = false,
                    onSelectRow = {}, onOpenRowOptions = {}, onRowOptionsRelease = {},
                    onFocusRow = { focused = it.primary.name },
                    onFocusProgramme = { _, p -> focused = p.title },
                    onProgramme = { _, p -> opened = p.title },
                )
            }
        }
        screen.until("channel focused") { focused == "One" }
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertThat(focused).isEqualTo("Show 2")

        // The clock can tick before the updated query arrives.
        start.value = slot
        screen.settle()
        schedule.value = shows.drop(1)
        screen.settle()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).isEqualTo("Show 2")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focused).isEqualTo("Show 3")
    }
}
