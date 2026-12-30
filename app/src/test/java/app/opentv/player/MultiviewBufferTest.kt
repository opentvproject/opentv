/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MultiviewBufferTest {
    private val mib = 1024L * 1024

    @Test
    fun `ordinary playback keeps its existing load control`() {
        assertThat(MultiviewBuffer.forPool(0, 160 * mib)).isNull()
    }

    @Test
    fun `all pooled players together target at most a third of the heap`() {
        for (slots in 1..4) for (heap in listOf(64, 128, 160, 192, 256, 512)) {
            val tile = checkNotNull(MultiviewBuffer.forPool(slots, heap * mib))
            assertThat(tile.targetBytes).isGreaterThan(0)
            assertThat(tile.targetBytes.toLong()).isAtMost(24 * mib)
            assertThat(tile.targetBytes.toLong() * slots).isAtMost(heap * mib / 3)
            assertThat(tile.maxMillis).isAtLeast(tile.minMillis)
            assertThat(tile.minMillis).isAtLeast(tile.resumeMillis)
            assertThat(tile.resumeMillis).isGreaterThan(tile.startMillis)
        }
    }

    @Test
    fun `refilling leaves room for three late four second segments`() {
        val tile = checkNotNull(MultiviewBuffer.forPool(3, 160 * mib))
        // Assume nothing from a segment is usable until its download completes.
        var buffered = tile.minMillis
        for (elapsed in listOf(5_216, 5_520, 5_632)) {
            buffered -= elapsed
            assertThat(buffered).isGreaterThan(0)
            buffered += 4_000
        }
        assertThat(tile.resumeMillis).isGreaterThan(4_000)
    }
}
