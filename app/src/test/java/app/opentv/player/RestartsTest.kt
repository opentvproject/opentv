/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RestartsTest {

    private val restarts = Restarts()

    private fun waits(patient: Boolean, played: Long = 0) =
        generateSequence { restarts.waitMillis(played, patient) }.take(100).toList()

    @Test
    fun `a stream that never starts gets two more tries`() {
        assertThat(waits(patient = false)).containsExactly(1_500L, 1_500L)
        assertThat(restarts.waitMillis(0, patient = false)).isNull()
        restarts.reset()
        assertThat(waits(patient = false)).hasSize(2)
    }

    @Test
    fun `a channel that was on is waited for`() {
        val waits = waits(patient = true)
        // The first is hardly noticed, and each is as long as the one before it or longer.
        assertThat(waits.first()).isLessThan(1_000L)
        assertThat(waits).isInOrder()
        // A router takes a minute or two to restart. After that a television left on is left in peace.
        assertThat(waits.sum()).isIn(com.google.common.collect.Range.closed(120_000L, 300_000L))
    }

    @Test
    fun `playing makes up for breaking off`() {
        // One that breaks off every half minute is reconnected at once every time.
        assertThat(waits(patient = true, played = 30_000)).isEqualTo(List(100) { 500L })
        restarts.reset()
        // One that never lasts isn't, and is left in the end.
        assertThat(waits(patient = true, played = 5_000)).hasSize(8)
        restarts.reset()
        // A film gets further with every try.
        assertThat(waits(patient = false, played = Long.MAX_VALUE)).isEqualTo(List(100) { 1_500L })
    }

    @Test
    fun `two devices on an account for one don't cut each other off for ever`() {
        val both = listOf(Restarts(), Restarts())
        var on = 0
        var cuts = 0
        // Whoever connects cuts the other off, and plays until the other has waited and does the same.
        var played = 60_000L
        while (cuts < 1_000) {
            played = both[on].waitMillis(played, patient = true) ?: break
            on = 1 - on
            cuts++
        }
        assertThat(cuts).isLessThan(30)
    }
}
