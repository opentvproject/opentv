/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReopeningTest {

    private val megabyte = 1_000_000L

    @Test
    fun `a server that ends every connection after half a minute is asked again at once`() {
        val reopening = Reopening { null }
        assertThat((1..200).map { reopening.waitMillis(20 * megabyte, 30_000) }.toSet()).containsExactly(0L)
        // A radio station brings little in that time.
        assertThat(reopening.waitMillis(150_000, 10_000)).isEqualTo(0)
    }

    /** Up to 0.15.8 a recording asked again at once whatever came, and saved the same clip until the storage was full. */
    @Test
    fun `a clip in place of the channel isn't fetched over and over`() {
        val reopening = Reopening { null }
        assertThat((1..9).map { reopening.waitMillis(5 * megabyte, 400) })
            .containsExactly(0L, 500L, 1_000L, 2_000L, 4_000L, 8_000L, 10_000L, 10_000L, 10_000L).inOrder()
        assertThat((1..5_000).maxOf { reopening.waitMillis(5 * megabyte, 400)!! }).isEqualTo(10_000L)
        // The channel is on.
        assertThat(reopening.waitMillis(50 * megabyte, 60_000)).isEqualTo(0)
        assertThat(reopening.waitMillis(5 * megabyte, 400)).isEqualTo(0)
    }

    @Test
    fun `a scrap is not the channel, and counts as nothing`() {
        val reopening = Reopening { tries -> if (tries < 3) tries * 1_000L else null }
        assertThat(reopening.waitMillis(0, 60_000)).isEqualTo(1_000)
        assertThat(reopening.waitMillis(4_000, 100)).isEqualTo(2_000)
        assertThat(reopening.failures).isEqualTo(2)
        assertThat(reopening.waitMillis(5 * megabyte, 400)).isEqualTo(0)
        assertThat(reopening.failures).isEqualTo(0)
        assertThat(listOf(reopening.failed(), reopening.waitMillis(0, 5), reopening.failed())).containsExactly(1_000L, 2_000L, null).inOrder()
    }
}
