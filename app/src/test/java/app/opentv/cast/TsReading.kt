/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.player.TsClock
import com.google.common.truth.Truth.assertWithMessage

/** What a television goes by: the clock, when each thing is shown, and the count of the packets. */
internal class TsReading(bytes: ByteArray) {
    val clocks = ArrayList<Long>()
    val shown = HashMap<Int, ArrayList<Long>>()

    /** Packets of pictures and sound after which one is missing or comes a second time. */
    val miscounted get() = odd.filter { it.first in shown }.map { it.second }
    private val odd = ArrayList<Pair<Int, String>>()
    val seams = ArrayList<Int>()

    init {
        val clock = TsClock()
        val counts = HashMap<Int, Int>()
        val before = HashMap<Int, Int>()
        for (o in 0 until bytes.size / 188 * 188 step 188) {
            val pid = ((bytes[o + 1].toInt() and 0x1F) shl 8) or (bytes[o + 2].toInt() and 0xFF)
            val control = bytes[o + 3].toInt()
            clock.read(bytes, o)?.let { clocks += it }
            if (control and 0x20 != 0 && bytes[o + 4].toInt() != 0 && bytes[o + 5].toInt() and 0x80 != 0) seams += o / 188
            if (pid != 0x1FFF && control and 0x10 != 0) {
                val count = control and 0x0F
                // The rules allow a packet to be sent twice, as the tables are that stand in front of every piece.
                val again = before[pid]?.let { b -> (0 until 188).all { bytes[b + it] == bytes[o + it] } } == true
                counts[pid]?.let { if ((it + 1) and 0x0F != count && !again) odd += pid to "packet ${o / 188} of $pid: $count after $it" }
                counts[pid] = count
                before[pid] = o
            }
            val p = o + 4 + if (control and 0x20 != 0) 1 + (bytes[o + 4].toInt() and 0xFF) else 0
            if (bytes[o + 1].toInt() and 0x40 != 0 && p + 14 <= o + 188 && bytes[p].toInt() == 0 && bytes[p + 1].toInt() == 0 && bytes[p + 2].toInt() == 1 && bytes[p + 7].toInt() and 0x80 != 0) {
                fun b(i: Int) = bytes[p + 9 + i].toLong() and 0xFF
                shown.getOrPut(pid) { ArrayList() } += ((b(0) and 0x0E) shl 29) or (b(1) shl 22) or ((b(2) and 0xFE) shl 14) or (b(3) shl 7) or (b(4) shr 1)
            }
        }
    }

    /** Fails if a television would stumble over it. */
    fun checkSmooth(what: String) {
        assertWithMessage("$what: the clock never goes back").that(clocks.zipWithNext().filter { (a, b) -> Math.floorMod(b - a, 1L shl 33) > 90_000 * 2 }).isEmpty()
        assertWithMessage("$what: every packet is counted").that(miscounted).isEmpty()
        // Pictures aren't sent in the order in which they are shown, but one after a seam never belongs before it.
        for ((pid, times) in shown) {
            assertWithMessage("$what: $pid").that(times.zipWithNext().filter { (a, b) -> Math.floorMod(b - a + 45_000, 1L shl 33) > 90_000 * 3 }).isEmpty()
        }
    }
}
