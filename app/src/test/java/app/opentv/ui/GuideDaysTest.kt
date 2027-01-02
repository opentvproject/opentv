/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import app.opentv.core.GuideFit
import app.opentv.data.model.Channel
import app.opentv.testing.ComposeScreen
import app.opentv.ui.channels.GuideDays
import app.opentv.ui.channels.GuideGrid
import app.opentv.ui.channels.HalfHours
import app.opentv.ui.channels.StripSpan
import app.opentv.ui.channels.TodayAndTime
import app.opentv.ui.theme.OpenTvTheme
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The date in the guide: today's above the channels, and one beside every time that isn't today's (#233). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuideDaysTest {
    @get:Rule val screen = ComposeScreen()
    private val languageAsBefore = Locale.getDefault()

    @After
    fun tearDown() = Locale.setDefault(languageAsBefore)

    private fun at(month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, month, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** The guide with one channel, [from] being its first half hour. What it says from left to right, down to the channel. */
    private fun guide(from: Long, now: Long): List<String> {
        val harbour = Channel(
            id = 1, sourceId = 1, streamId = "1", name = "Harbour", categoryId = null, logoUrl = null,
            epgChannelId = null, number = 1, streamUrl = "http://127.0.0.1:9/1",
        )
        screen.show {
            OpenTvTheme {
                GuideGrid(
                    rows = listOf(ChannelsViewModel.Row(harbour, listOf(harbour), null, null, emptyList())),
                    windowStartMillis = from,
                    nowMillis = now,
                    selectedKey = null,
                    onSelectRow = {},
                    onOpenRowOptions = {},
                    onRowOptionsRelease = {},
                    onFocusRow = {},
                    showIndicators = false,
                )
            }
        }
        screen.until("the guide") { "Harbour" in screen.texts() }
        return screen.texts().takeWhile { "Harbour" !in it && it != "1" }
    }

    @Test
    fun onlyNearbyLabelsAreComposedAndTheRulerKeepsItsFullWidth() {
        Locale.setDefault(Locale.UK)
        val from = at(12, 29, 23)
        val span = mutableStateOf<StripSpan?>(null)
        var width = 0
        screen.show {
            OpenTvTheme {
                Row(Modifier.horizontalScroll(rememberScrollState()).onSizeChanged { width = it.width }) {
                    HalfHours(from, GuideDays.dayOf(from), count = 4, height = 28.dp, span = span.value)
                }
            }
        }
        screen.until("full ruler") { screen.texts().size == 4 && width > 0 }
        val fullWidth = width
        span.value = StripSpan(0, 1)
        screen.settle()
        assertThat(screen.texts()).containsExactly("23:00")
        assertThat(width).isEqualTo(fullWidth)
        // Only one pixel of each label's cell is visible at the day boundary.
        val midnight = fullWidth / 2
        span.value = StripSpan(midnight - 1, midnight + 1)
        screen.settle()
        assertThat(screen.texts()).containsExactly("23:30", "00:00 Wed, 30 Dec").inOrder()
        assertThat(width).isEqualTo(fullWidth)
        span.value = StripSpan(fullWidth - 1, fullWidth)
        screen.settle()
        assertThat(screen.texts()).containsExactly("00:30 Wed, 30 Dec")
        assertThat(width).isEqualTo(fullWidth)
    }

    @Test
    fun `past midnight every time says which day it is`() {
        Locale.setDefault(Locale.UK)
        val evening = guide(from = at(12, 29, 22, 30), now = at(12, 29, 22, 41))
        assertThat(evening.take(7)).containsExactly(
            "Tue, 29 Dec", "22:41", "22:30", "23:00", "23:30", "00:00 Wed, 30 Dec", "00:30 Wed, 30 Dec",
        ).inOrder()

        // Then that day is today.
        val night = guide(from = at(12, 30, 0), now = at(12, 30, 0, 5))
        assertThat(night.take(5)).containsExactly("Wed, 30 Dec", "00:05", "00:00", "00:30", "01:00").inOrder()
    }

    @Test
    fun `on another day every time says so, and the corner still says what today is`() {
        Locale.setDefault(Locale.UK)
        val thursday = guide(from = at(12, 31, 0), now = at(12, 29, 22, 41))
        assertThat(thursday.take(4)).containsExactly("Tue, 29 Dec", "22:41", "00:00 Thu, 31 Dec", "00:30 Thu, 31 Dec").inOrder()
        assertThat(thursday.drop(2).filter { "Thu, 31 Dec" !in it }).isEmpty()
    }

    @Test
    fun `narrowing the guide remeasures dates and moves the time labels together`() {
        Locale.setDefault(Locale.UK)
        val scale = mutableFloatStateOf(GuideFit.MINUTE_DP)
        screen.show {
            OpenTvTheme {
                Row {
                    HalfHours(at(12, 30, 0), GuideDays.dayOf(at(12, 29, 23)), 2, 28.dp, scale.floatValue)
                }
            }
        }
        assertThat(screen.texts()).containsExactly("00:00 Wed, 30 Dec", "00:30 Wed, 30 Dec").inOrder()

        scale.floatValue = 72f / 30
        screen.settle()
        val labels = screen.texts()
        assertThat(labels.map { it.take(5) }).containsExactly("00:00", "00:30").inOrder()
        assertThat(screen.cutOff()).isEmpty()
        assertThat(screen.bounds(labels[1]).left - screen.bounds(labels[0]).left).isEqualTo(72f * 2)
    }

    @Test
    fun `it is written the way the language does, and always fits`() {
        val months = 1..12
        for (tag in LANGUAGES) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            screen.show { }
            screen.show {
                OpenTvTheme {
                    Column {
                        // Of every month a night, from every day of the week to the next.
                        for (month in months) Row {
                            TodayAndTime(at(month, 9 + month, 23), Modifier.width(GuideFit.CHANNEL_COLUMN_DP.dp).height(28.dp))
                            HalfHours(at(month, 9 + month, 23), GuideDays.dayOf(at(1, 1, 0)), count = 4, height = 28.dp)
                        }
                    }
                }
            }
            screen.until("the dates in $tag") { screen.texts().size == (2 + 4) * months.count() }
            assertWithMessage(tag).that(screen.cutOff()).isEmpty()
            // More than the bare time.
            val labels = screen.texts().chunked(2 + 4).flatMap { it.drop(2) }
            assertWithMessage(tag).that(labels.filter { it.length < "00:00 9/12".length }).isEmpty()
        }
    }

    @Test
    fun `where there is no room for both, the date gives way to the time`() {
        Locale.setDefault(Locale.UK)
        screen.show { OpenTvTheme { TodayAndTime(at(12, 29, 22, 41), Modifier.width(100.dp).height(28.dp)) } }
        assertThat(screen.texts()).containsExactly("Tue, 29 Dec", "22:41").inOrder()
        assertThat(screen.cutOff()).containsExactly("Tue, 29 Dec")
    }

    private companion object {
        val LANGUAGES = (
            "en-GB en-US ar bg cs da de el es fa fi fr hi hr hu id it ja ko nb nl pl pt-BR pt ro ru sk sv th tr uk vi zh"
            ).split(" ")
    }
}
