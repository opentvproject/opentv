/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** Every wait in here passes at once, on a clock of its own. */
class EvenFlowTest {
    private var now = 0L
    private val clock: Double get() = now / 1e9
    private val flow = EvenFlow(inHand = 6.0, nanoTime = { now }, sleep = { now += it * 1_000_000 })

    /** When something came, and how many seconds of the channel had come by then. */
    private val came = ArrayList<Pair<Double, Double>>()

    /** So many seconds of a channel, at a hundred packets a second. */
    private fun give(seconds: Double, hurry: Boolean = false) {
        val bytes = ByteArray((seconds * 100).toInt() * PACKET)
        flow.give(bytes, seconds, { hurry }) { _, length ->
            came += clock to (came.lastOrNull()?.second ?: 0.0) + length / PACKET / 100.0
        }
    }

    private fun longestSilence(from: Double = 0.0) = came.filter { it.first >= from }.zipWithNext { a, b -> b.first - a.first }.max()

    @Test
    fun `the first seconds come at once, and the others in their time`() {
        repeat(60) { give(1.0) }
        assertThat(came.last { it.first == 0.0 }.second).isWithin(0.2).of(6.0)
        for ((at, seconds) in came) assertWithMessage("after $at s").that(seconds - at).isWithin(0.2).of(6.0 - if (at == 0.0) 6.0 - seconds else 0.0)
        assertThat(longestSilence()).isLessThan(0.2)
    }

    @Test
    fun `a channel that comes by the lump is handed on evenly`() {
        // Four seconds every four seconds, as from a provider whose pieces are that long. Eleven came at once.
        var had = 0
        fun there() = 11 + (clock / 4).toInt() * 4
        while (clock < 120) {
            while (had >= there()) now += 20_000_000
            give(1.0)
            had++
        }
        assertThat(longestSilence()).isLessThan(0.2)
        assertThat(flow.ranDry).isFalse()
    }

    @Test
    fun `one that has shown everything is given enough at once again`() {
        repeat(8) { give(1.0) }
        assertThat(flow.ranDry).isFalse()
        now += 7_000_000_000
        assertThat(flow.ranDry).isTrue()
        flow.startOver()
        assertThat(flow.ranDry).isFalse()
        val again = clock
        val before = came.last().second
        repeat(20) { give(1.0) }
        assertThat(came.last { it.first == again }.second - before).isWithin(0.2).of(6.0)
        assertThat(longestSilence(from = again)).isLessThan(0.2)
    }

    @Test
    fun `it isn't held back when there is too much waiting, nor kept waiting for that afterwards`() {
        repeat(30) { give(1.0, hurry = true) }
        assertThat(clock).isEqualTo(0.0)
        repeat(30) { give(1.0) }
        assertThat(clock).isWithin(0.3).of(30.0)
        assertThat(longestSilence()).isLessThan(0.2)
    }

    @Test
    fun `every packet comes whole, and in its turn`() {
        val bytes = ByteArray(1_237 * PACKET) { (it % 249).toByte() }
        val got = java.io.ByteArrayOutputStream()
        flow.give(bytes, 3.37) { from, length ->
            assertThat(from % PACKET).isEqualTo(0)
            assertThat(length % PACKET).isEqualTo(0)
            got.write(bytes, from, length)
        }
        assertThat(got.toByteArray()).isEqualTo(bytes)
    }

    @Test
    fun `a piece too small for all its portions still comes whole`() {
        give(0.02)
        flow.give(ByteArray(3 * PACKET), 5.0) { _, length -> came += clock to length.toDouble() }
        assertThat(came.drop(1).sumOf { it.second }).isEqualTo(3.0 * PACKET)
    }

    private companion object {
        const val PACKET = 188
    }
}
