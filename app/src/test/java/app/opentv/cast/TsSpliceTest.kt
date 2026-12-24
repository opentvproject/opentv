/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.player.TsClock
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TsSpliceTest {
    private val clip = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }.let { it.copyOf(it.size / 188 * 188) }

    /** The clip as it would come from a provider whose clock stands [by] further on. */
    private fun moved(by: Long): ByteArray {
        // Its own tool would prove nothing about itself, so this is done here, bit by bit.
        val out = clip.copyOf()
        val clock = TsClock()
        for (o in 0 until out.size step 188) {
            clock.read(clip, o)?.let { time ->
                val t = Math.floorMod(time + by, 1L shl 33)
                out[o + 6] = (t ushr 25).toByte(); out[o + 7] = (t ushr 17).toByte(); out[o + 8] = (t ushr 9).toByte(); out[o + 9] = (t ushr 1).toByte()
                out[o + 10] = (((t and 1) shl 7).toInt() or (out[o + 10].toInt() and 0x7F)).toByte()
            }
            val control = out[o + 3].toInt()
            val p = o + 4 + if (control and 0x20 != 0) 1 + (out[o + 4].toInt() and 0xFF) else 0
            if (out[o + 1].toInt() and 0x40 == 0 || p + 14 > o + 188 || out[p].toInt() != 0 || out[p + 1].toInt() != 0 || out[p + 2].toInt() != 1) continue
            val stamps = when (out[p + 7].toInt() and 0xC0) { 0x80 -> 1; 0xC0 -> 2; else -> 0 }
            for (n in 0 until stamps) {
                val at = p + 9 + 5 * n
                fun b(i: Int) = out[at + i].toLong() and 0xFF
                val t = Math.floorMod((((b(0) and 0x0E) shl 29) or (b(1) shl 22) or ((b(2) and 0xFE) shl 14) or (b(3) shl 7) or (b(4) shr 1)) + by, 1L shl 33)
                out[at] = ((b(0).toInt() and 0xF1) or ((t ushr 29).toInt() and 0x0E)).toByte()
                out[at + 1] = (t ushr 22).toByte()
                out[at + 2] = (((t ushr 14).toInt() and 0xFE) or 1).toByte()
                out[at + 3] = (t ushr 7).toByte()
                out[at + 4] = (((t shl 1).toInt() and 0xFE) or 1).toByte()
            }
        }
        return out
    }

    private fun smooth(all: ByteArray, what: String) = TsReading(all).checkSmooth(what)

    @Test
    fun `what goes on by itself is left alone`() {
        val splice = TsSplice()
        assertThat(splice.join(clip, broken = false)).isSameInstanceAs(clip)
    }

    @Test
    fun `the first piece is left alone even if it comes after a break`() {
        assertThat(TsSplice().join(clip, broken = true)).isEqualTo(clip)
    }

    @Test
    fun `a channel that begins again goes on where it was`() {
        val splice = TsSplice()
        var all = ByteArray(0)
        repeat(4) { all += splice.join(clip, broken = it > 0) }
        smooth(all, "the same clip again and again")
        assertThat(TsReading(all).clocks.size).isEqualTo(4 * TsReading(clip).clocks.size)
        assertThat(TsReading(all).seams).containsExactlyElementsIn(TsReading(clip).seams)
    }

    @Test
    fun `an encoder that starts anew may count from anywhere`() {
        for (by in listOf(90_000L * 3_600, -5_000L, 1L shl 32, (1L shl 33) - 90_000)) {
            val splice = TsSplice()
            smooth(splice.join(clip, false) + splice.join(moved(by), true) + splice.join(clip, true), "a clock that jumps by $by")
        }
    }

    @Test
    fun `pieces after a seam go on by themselves`() {
        val half = clip.size / 188 / 2 * 188
        val splice = TsSplice()
        val all = splice.join(clip, false) + splice.join(clip.copyOfRange(0, half), true) + splice.join(clip.copyOfRange(half, clip.size), false)
        smooth(all, "in halves")
    }

    @Test
    fun `the clock may run out in the middle`() {
        // It starts again from nothing once a day.
        val first = TsReading(clip).clocks.first()
        val late = moved((1L shl 33) - first - 45_000)
        assertThat(TsReading(late).clocks.let { it.first() > it.last() }).isTrue()
        val splice = TsSplice()
        smooth(splice.join(late, false) + splice.join(late, true) + splice.join(clip, true), "past the end of the count")
    }

    @Test
    fun `the pieces that came in aren't changed`() {
        val before = clip.copyOf()
        val splice = TsSplice()
        splice.join(clip, false)
        splice.join(clip, true)
        assertThat(clip).isEqualTo(before)
    }

    @Test
    fun `rubbish does no harm`() {
        val splice = TsSplice()
        splice.join(clip, false)
        val rubbish = ByteArray(188 * 50) { (it * 31 + it / 7).toByte() }
        assertThat(splice.join(rubbish, true).size).isEqualTo(rubbish.size)
        assertThat(splice.join(ByteArray(100), true).size).isEqualTo(100)
        assertThat(splice.join(ByteArray(0), true).size).isEqualTo(0)
    }
}
