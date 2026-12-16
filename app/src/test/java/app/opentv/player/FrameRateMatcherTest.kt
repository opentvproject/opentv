/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import app.opentv.player.FrameRateMatcher.Mode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FrameRateMatcherTest {

    private val hd60 = Mode(1, 1920, 1080, 60f)
    private val hd5994 = Mode(2, 1920, 1080, 59.94f)
    private val hd50 = Mode(3, 1920, 1080, 50f)
    private val hd24 = Mode(4, 1920, 1080, 24f)
    private val hd23976 = Mode(5, 1920, 1080, 23.976f)
    private val hd25 = Mode(6, 1920, 1080, 25f)
    private val uhd50 = Mode(7, 3840, 2160, 50f)
    private val tv = listOf(hd60, hd5994, hd50, hd24, hd23976, hd25, uhd50)

    @Test
    fun `a European broadcast goes to 50 Hz, not the flickery 25`() {
        assertThat(FrameRateMatcher.pick(tv, hd60, 25f)).isEqualTo(hd50)
        assertThat(FrameRateMatcher.pick(tv, hd60, 50f)).isEqualTo(hd50)
    }

    @Test
    fun `film goes to the TV's own film rate`() {
        assertThat(FrameRateMatcher.pick(tv, hd60, 23.976f)).isEqualTo(hd23976)
        assertThat(FrameRateMatcher.pick(tv, hd50, 24f)).isEqualTo(hd24)
    }

    @Test
    fun `NTSC rates go to 59_94, which 60 Hz does not count as`() {
        assertThat(FrameRateMatcher.pick(tv, hd60, 29.97f)).isEqualTo(hd5994)
        assertThat(FrameRateMatcher.pick(tv, hd50, 59.94f)).isEqualTo(hd5994)
    }

    @Test
    fun `no switch when the screen already suits, or the rate is unknown`() {
        assertThat(FrameRateMatcher.pick(tv, hd50, 25f)).isNull()
        assertThat(FrameRateMatcher.pick(tv, hd60, 30f)).isNull()
        assertThat(FrameRateMatcher.pick(tv, hd60, -1f)).isNull()
        assertThat(FrameRateMatcher.pick(tv, hd60, Float.NaN)).isNull()
    }

    @Test
    fun `never changes resolution to find a rate`() {
        assertThat(FrameRateMatcher.pick(listOf(hd60, uhd50), hd60, 25f)).isNull()
    }

    @Test
    fun `whole multiples only`() {
        assertThat(FrameRateMatcher.multipleOf(50f, 25f)).isEqualTo(2)
        assertThat(FrameRateMatcher.multipleOf(47.952f, 23.976f)).isEqualTo(2)
        assertThat(FrameRateMatcher.multipleOf(60f, 29.97f)).isNull()
        assertThat(FrameRateMatcher.multipleOf(60f, 25f)).isNull()
    }
}
