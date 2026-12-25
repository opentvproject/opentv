/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StandstillTest {
    private val standstill = Standstill()

    /** What the clock says when the film is opened. A television is never just switched on. */
    private var now = 5_000_000L

    /** Half a second goes by, and the film is at [position]. */
    private fun at(position: Long, meantToMove: Boolean = true): Long {
        now += 500
        return standstill.millis(position, now, meantToMove)
    }

    @Test
    fun `a film that plays never stands still for long`() {
        assertThat((0L..200L).maxOf { at(it * 500) }).isAtMost(1_000L)
        // At a quarter of its speed as well.
        assertThat((0L..200L).maxOf { at(100_000 + it * 125) }).isAtMost(4_000L)
    }

    @Test
    fun `one that breaks off does, though it gets a few pictures further with every try`() {
        at(600_000)
        assertThat((1L..40L).map { at(600_000 + it * 20) }.last()).isEqualTo(20_000L)
        // The connection was only slow: it goes on, and all is well.
        assertThat(at(601_500)).isEqualTo(0L)
    }

    @Test
    fun `one that is paused or being opened may take its time`() {
        at(600_000)
        assertThat((1..200).maxOf { at(600_000, meantToMove = false) }).isEqualTo(0L)
        // Counted from when it goes on.
        assertThat(at(600_000)).isEqualTo(500L)
    }
}
