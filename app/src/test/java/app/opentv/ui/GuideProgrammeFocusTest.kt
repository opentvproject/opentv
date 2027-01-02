/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.GuideAppearance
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

    private val slot = 30 * 60_000L
    private val shows = List(5) { i ->
        Programme(
            id = i + 1L, feedId = 1, epgChannelId = "one",
            startUtcMillis = i * slot, endUtcMillis = (i + 1) * slot, title = "Show $i",
        )
    }
    private val start = mutableStateOf(0L)
    private val schedule = mutableStateOf(shows)
    private var focused = ""
    private var opened = ""

    /** The guide of one channel, with the highlight on the channel. */
    private fun open() {
        val channel = Channel(
            id = 1, sourceId = 1, streamId = "one", name = "One", categoryId = null, logoUrl = null,
            epgChannelId = "one", number = 1, streamUrl = "http://127.0.0.1:9/one",
        )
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
    }

    /** All rows share how far the guide is scrolled. The one with the shortest guide must not decide that for the others. */
    @Test fun aChannelWithAShorterGuideDoesNotPullTheOthersBack() {
        fun row(id: Long, name: String, count: Int): ChannelsViewModel.Row {
            val channel = Channel(
                id = id, sourceId = 1, streamId = name, name = name, categoryId = null, logoUrl = null,
                epgChannelId = name, number = id.toInt(), streamUrl = "http://127.0.0.1:9/$name",
            )
            val programmes = List(count) { i ->
                Programme(
                    id = id * 100 + i, feedId = 1, epgChannelId = name,
                    startUtcMillis = i * slot, endUtcMillis = (i + 1) * slot, title = "$name $i",
                )
            }
            return ChannelsViewModel.Row(channel, listOf(channel), null, null, programmes)
        }
        val long = row(1, "Long", 40)
        val rows = mutableStateOf(listOf(long))
        screen.show {
            OpenTvTheme {
                GuideGrid(
                    rows.value, windowStartMillis = 0, nowMillis = 0, selectedKey = null,
                    focusRequestKey = long.key, focusRequestId = 1, showIndicators = false,
                    onSelectRow = {}, onOpenRowOptions = {}, onRowOptionsRelease = {},
                    onFocusRow = { focused = it.primary.name },
                    onFocusProgramme = { _, p -> focused = p.title },
                    onProgramme = { _, p -> opened = p.title },
                )
            }
        }
        screen.until("channel focused") { focused == "Long" }
        repeat(20) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertThat(focused).isEqualTo("Long 19")
        val before = screen.bounds("Long 19")

        // It comes into view with the rows below.
        rows.value = listOf(long, row(2, "Short", 3))
        screen.settle()
        assertThat(screen.bounds("Long 19")).isEqualTo(before)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focused).isEqualTo("Long 20")
    }

    /** The list of categories slides in next to the guide, and out again. */
    @Test fun programmesKeepTheirSizeWhileTheCategoriesSlideIn() {
        val channel = Channel(
            id = 1, sourceId = 1, streamId = "one", name = "One", categoryId = null, logoUrl = null,
            epgChannelId = "one", number = 1, streamUrl = "http://127.0.0.1:9/one",
        )
        val row = ChannelsViewModel.Row(channel, listOf(channel), null, null, schedule.value)
        val categories = mutableStateOf(0.dp)
        screen.show {
            OpenTvTheme {
                Box(Modifier.padding(start = categories.value)) {
                    GuideGrid(
                        listOf(row), windowStartMillis = start.value, nowMillis = start.value, selectedKey = null,
                        focusRequestKey = null, focusRequestId = 0, showIndicators = false,
                        onSelectRow = {}, onOpenRowOptions = {}, onRowOptionsRelease = {}, onFocusRow = {}, onProgramme = { _, _ -> },
                        appearance = GuideAppearance(hours = 2),
                    )
                }
            }
        }
        val atFirst = screen.bounds("Show 1")
        for (width in listOf(40.dp, 120.dp, 200.dp, 40.dp, 0.dp)) {
            categories.value = width
            screen.settle()
            val now = screen.bounds("Show 1")
            assertThat(now.width).isEqualTo(atFirst.width)
            assertThat(now.left - atFirst.left).isEqualTo(with(Density(ApplicationProvider.getApplicationContext())) { width.toPx() })
        }
    }

    /** Half an hour goes by. The clock can tick before the updated query arrives. */
    private fun halfAnHourLater() {
        start.value += slot
        screen.settle()
        schedule.value = schedule.value.drop(1)
        screen.settle()
    }

    private fun press(key: Int) {
        val at = SystemClock.uptimeMillis()
        screen.activity.dispatchKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, key, 0))
        screen.activity.dispatchKeyEvent(KeyEvent(at, at + 15, KeyEvent.ACTION_UP, key, 0))
        screen.settle()
    }

    @Test fun movingTheWindowAndDroppingAnExpiredShowKeepsTheFocusedProgramme() {
        open()
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertThat(focused).isEqualTo("Show 2")

        halfAnHourLater()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).isEqualTo("Show 2")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focused).isEqualTo("Show 3")
    }

    /** What is on now is where Right leads to from a channel, and the guide is left open on it for hours. */
    @Test fun whenTheFocusedProgrammeEndsTheNextOneIsFocused() {
        open()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focused).isEqualTo("Show 0")

        halfAnHourLater()
        assertThat(focused).isEqualTo("Show 1")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).isEqualTo("Show 1")

        halfAnHourLater()
        assertThat(focused).isEqualTo("Show 2")
        // Nor is it lost when a refresh of the guide brings the same show at another time.
        schedule.value = schedule.value.map { if (it.title == "Show 2") it.copy(startUtcMillis = it.startUtcMillis + 60_000) else it }
        screen.settle()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).isEqualTo("Show 2")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focused).isEqualTo("Show 3")
        halfAnHourLater()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertThat(opened).isEqualTo("Show 3")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertThat(focused).isEqualTo("One")
    }
}
