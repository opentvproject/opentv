/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import app.opentv.ui.player.BarNames.Button
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BarNamesTest {
    /** Rewind, Pause, Forward, Info, Channels, Number, Subtitles. */
    private val bar = listOf(
        Button(50f, plain = true), Button(40f, plain = true), Button(60f, plain = true),
        Button(30f), Button(65f), Button(60f), Button(70f),
    )
    private val all = bar.sumOf { it.width.toDouble() }.toFloat()

    @Test
    fun `with room for all of them, every button has its name`() {
        assertThat(BarNames.shown(bar, all)).containsExactly(0, 1, 2, 3, 4, 5, 6)
        assertThat(BarNames.shown(bar, all * 3)).hasSize(7)
    }

    @Test
    fun `the arrows and pause are the first to go without`() {
        assertThat(BarNames.shown(bar, all - 1)).containsExactly(3, 4, 5, 6, 0)
        assertThat(BarNames.shown(bar, 30f + 65 + 60 + 70 + 60)).containsExactly(3, 4, 5, 6)
    }

    @Test
    fun `then the names from the right, and there is always space for the longest that is hidden`() {
        assertThat(BarNames.shown(bar, 30f + 65 + 60 + 70)).containsExactly(3, 4, 5)
        assertThat(BarNames.shown(bar, 30f + 65 + 70)).containsExactly(3, 4)
        assertThat(BarNames.shown(bar, 30f + 65 + 69)).containsExactly(3)
        assertThat(BarNames.shown(bar, 30f + 69)).isEmpty()
    }

    @Test
    fun `a bar that is too long without any names has none`() {
        assertThat(BarNames.shown(bar, 0f)).isEmpty()
        assertThat(BarNames.shown(bar, -200f)).isEmpty()
        assertThat(BarNames.shown(emptyList(), 100f)).isEmpty()
    }
}
