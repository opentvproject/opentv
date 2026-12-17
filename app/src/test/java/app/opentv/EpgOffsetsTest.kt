/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Programme
import app.opentv.data.repo.EpgOffsets
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The arithmetic behind "this channel's guide is an hour out". It is applied on every read of the
 * guide, so a slip shows up everywhere at once: the grid, the banner, catch-up and reminders.
 */
class EpgOffsetsTest {

    private val hour = 60L * 60L * 1000L
    private val t0 = 1_800_000_000_000L

    private fun programme(id: String, start: Long, title: String = "P") =
        Programme(feedId = 1, epgChannelId = id, startUtcMillis = start, endUtcMillis = start + hour, title = title)

    @Test
    fun `a correction moves start and end together`() {
        val shifted = EpgOffsets.shift(programme("bbc1", t0), mapOf("bbc1" to 60))
        assertThat(shifted.startUtcMillis).isEqualTo(t0 + hour)
        assertThat(shifted.endUtcMillis).isEqualTo(t0 + 2 * hour)
    }

    @Test
    fun `only the corrected guide channel moves`() {
        val offsets = mapOf("bbc1" to -30)
        val other = programme("itv", t0)
        assertThat(EpgOffsets.shift(other, offsets)).isSameInstanceAs(other)
        assertThat(EpgOffsets.shift(programme("bbc1", t0), offsets).startUtcMillis).isEqualTo(t0 - hour / 2)
    }

    @Test
    fun `no corrections returns the very same list`() {
        val list = listOf(programme("a", t0))
        assertThat(EpgOffsets.shiftAll(list, emptyMap())).isSameInstanceAs(list)
        assertThat(EpgOffsets.shiftIntoWindow(list, emptyMap(), t0, t0 + hour)).isSameInstanceAs(list)
    }

    @Test
    fun `the read window widens by the largest correction either way`() {
        assertThat(EpgOffsets.maxSpreadMillis(mapOf("a" to 30, "b" to -120))).isEqualTo(2 * hour)
        assertThat(EpgOffsets.maxSpreadMillis(emptyMap())).isEqualTo(0L)
    }

    @Test
    fun `a programme moved into the window is kept and one moved out is dropped`() {
        val offsets = mapOf("late" to 120, "early" to -120)
        val window = t0 until t0 + hour
        val rows = listOf(
            // Published two hours before the window; corrected two hours later lands inside it.
            programme("late", t0 - 2 * hour, "moved in"),
            // Published inside the window; corrected two hours earlier it falls out of it.
            programme("early", t0, "moved out"),
            programme("plain", t0, "untouched"),
        )
        val result = EpgOffsets.shiftIntoWindow(rows, offsets, window.first, window.last + 1)
        assertThat(result.map { it.title }).containsExactly("moved in", "untouched")
    }

    @Test
    fun `the window result is in start order after shifting`() {
        val offsets = mapOf("b" to -30)
        val rows = listOf(programme("a", t0), programme("b", t0 + hour / 2))
        val result = EpgOffsets.shiftIntoWindow(rows, offsets, t0 - hour, t0 + 2 * hour)
        assertThat(result.map { it.epgChannelId }).containsExactly("a", "b").inOrder()
        assertThat(result.map { it.startUtcMillis }).isInOrder()
    }

    @Test
    fun `now by the corrected clock is an earlier published time for a late guide`() {
        assertThat(EpgOffsets.publishedTimeFor(mapOf("x" to 60), "x", t0)).isEqualTo(t0 - hour)
        assertThat(EpgOffsets.publishedTimeFor(mapOf("x" to 60), "y", t0)).isEqualTo(t0)
    }

    @Test
    fun `labels read the way people say them`() {
        assertThat(EpgOffsets.label(60)).isEqualTo("+1 h")
        assertThat(EpgOffsets.label(-30)).isEqualTo("−30 min")
        assertThat(EpgOffsets.label(90)).isEqualTo("+1 h 30 min")
        assertThat(EpgOffsets.label(0)).isEqualTo("0")
    }
}
