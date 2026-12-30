/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PicturePaceTest {
    private var now = 50_000 * MILLIS
    private val pace = PicturePace { now }

    /** Shows [pictures] one after another, each [every] nanoseconds after the last. */
    private fun play(pictures: Int, every: Long) = repeat(pictures) {
        now += every
        pace.shown(now)
    }

    @Test
    fun `an American broadcast shows 29,97 pictures a second and none stands longer than its turn`() {
        play(600, every = 33_366_667)
        val lately = pace.lately()
        assertThat(lately.perSecond).isWithin(0.01f).of(29.97f)
        assertThat(lately.longestMillis).isEqualTo(33)
        assertThat(lately.standingMillis).isEqualTo(0)
    }

    @Test
    fun `sixty pictures a second for an hour are counted right too`() {
        play(60 * 3_600, every = 16_683_333)
        assertThat(pace.lately().perSecond).isWithin(0.01f).of(59.94f)
    }

    @Test
    fun `a picture that stood still for a moment is told, and forgotten after eight seconds`() {
        play(100, every = 20 * MILLIS)
        play(1, every = 700 * MILLIS)
        play(100, every = 20 * MILLIS)
        assertThat(pace.lately().longestMillis).isEqualTo(700)
        play(400, every = 20 * MILLIS)
        assertThat(pace.lately().longestMillis).isEqualTo(20)
    }

    @Test
    fun `a picture that is standing still now is told while it lasts`() {
        play(100, every = 20 * MILLIS)
        now += 3_000 * MILLIS
        val lately = pace.lately()
        assertThat(lately.standingMillis).isEqualTo(3_000)
        assertThat(lately.longestMillis).isEqualTo(3_000)
        assertThat(lately.perSecond).isLessThan(25f)
    }

    @Test
    fun `the time before the first picture of a stream isn't counted with the one before`() {
        play(100, every = 20 * MILLIS)
        now += 5_000 * MILLIS
        pace.startAfresh()
        assertThat(pace.lately().longestMillis).isEqualTo(0)
        play(2, every = 40 * MILLIS)
        assertThat(pace.lately().longestMillis).isEqualTo(40)
    }

    @Test
    fun `a stream without its first picture is waited for from its start`() {
        pace.startAfresh()
        now += 2_500 * MILLIS
        assertThat(pace.lately().standingMillis).isEqualTo(2_500)
        assertThat(pace.lately().perSecond).isEqualTo(0f)
    }

    @Test
    fun `a picture handed over before its time hasn't been standing`() {
        play(10, every = 40 * MILLIS)
        pace.shown(now + 40 * MILLIS)
        assertThat(pace.lately().standingMillis).isEqualTo(0)
    }

    private companion object {
        const val MILLIS = 1_000_000L
    }
}
