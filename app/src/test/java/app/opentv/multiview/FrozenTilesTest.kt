/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.multiview

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FrozenTilesTest {
    private val tiles = FrozenTiles()

    @Test
    fun `pictures that move are nothing to talk about`() {
        repeat(300) { assertThat(tiles.tooMuch(listOf(40, 0, 1_200))).isFalse() }
    }

    @Test
    fun `one hiccup of a few seconds isn't either`() {
        val hiccup = listOf(1_000L, 2_000L, 3_000L, 4_000L)
        hiccup.forEach { assertThat(tiles.tooMuch(listOf(0, it))).isFalse() }
        repeat(100) { assertThat(tiles.tooMuch(listOf(0, 0))).isFalse() }
    }

    @Test
    fun `a picture that stands still for seven seconds is`() {
        val told = (1..10).firstOrNull { tiles.tooMuch(listOf(it * 1_000L, 0)) }
        assertThat(told).isEqualTo(6)
    }

    @Test
    fun `and so are several shorter stops within a minute, whichever picture it is`() {
        var told = false
        repeat(3) { round ->
            listOf(1_000L, 2_000L, 3_000L).forEach { still ->
                told = told || tiles.tooMuch(if (round % 2 == 0) listOf(still, 0) else listOf(0, still))
            }
            repeat(10) { told = told || tiles.tooMuch(listOf(0, 0)) }
        }
        assertThat(told).isTrue()
    }

    @Test
    fun `the same stops spread over several minutes aren't`() {
        repeat(5) {
            assertThat(tiles.tooMuch(listOf(2_500, 0))).isFalse()
            repeat(59) { assertThat(tiles.tooMuch(listOf(0, 0))).isFalse() }
        }
    }
}
