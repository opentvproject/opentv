/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.recording.ReconnectPolicy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Up to 0.15.8 every recording was given up after some seconds without a picture, however long the programme still ran. */
class ReconnectPolicyTest {

    @Test
    fun `a booked recording keeps trying, ever less often`() {
        for (begun in listOf(true, false)) {
            assertThat((1..11).map { ReconnectPolicy.waitMillis(it, ends = true, begun)!! / 1_000.0 })
                .containsExactly(1.5, 1.5, 1.5, 1.5, 3.0, 6.0, 12.0, 24.0, 30.0, 30.0, 30.0).inOrder()
            // All night, if need be.
            assertThat(ReconnectPolicy.waitMillis(5_000, ends = true, begun)).isEqualTo(30_000L)
        }
    }

    @Test
    fun `one without an end is given up at some point`() {
        // Nothing has come of it so far: its user should know soon.
        assertThat((1..5).map { ReconnectPolicy.waitMillis(it, ends = false, begun = false) })
            .containsExactly(1_500L, 1_500L, 1_500L, 1_500L, null).inOrder()
        // The channel was on, and gets as long to come back as the player gives it.
        val waits = generateSequence(1) { it + 1 }.map { ReconnectPolicy.waitMillis(it, ends = false, begun = true) }.takeWhile { it != null }
        assertThat(waits.sumOf { it!! }).isIn(100_000L..130_000L)
    }
}
