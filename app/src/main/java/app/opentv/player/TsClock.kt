/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/**
 * Follows the clock of an MPEG transport stream, which counts 90 000 a second.
 *
 * A stream with several programmes has several clocks that have nothing to do with each other, so only
 * the first of them counts, for as long as it is there.
 */
internal class TsClock {
    /** Which packets carry it, and how many have come since the last that did. */
    private var pid = -1
    private var since = 0

    /** The time in the packet at [at] of [bytes]. Null if it has none, or that of another clock. */
    fun read(bytes: ByteArray, at: Int = 0): Long? {
        since++
        val time = timeIn(bytes, at) ?: return null
        val from = ((bytes[at + 1].toInt() and 0x1f) shl 8) or (bytes[at + 2].toInt() and 0xff)
        if (from != pid && pid >= 0 && since < GONE_PACKETS) return null
        pid = from
        since = 0
        return time
    }

    /** What comes next is another stream. */
    fun reset() {
        pid = -1
    }

    companion object {
        /** It comes at least every tenth of a second, and this is more than any channel sends in that time. */
        private const val GONE_PACKETS = 5_000
        private const val MAX_STEP_MILLIS = 5_000L
        private const val WRAP = 1L shl 33

        /** The time in the packet at [at] of [bytes], whichever clock it is. */
        fun timeIn(bytes: ByteArray, at: Int = 0): Long? {
            val control = (bytes[at + 3].toInt() shr 4) and 0x3
            if (control != 2 && control != 3) return null
            val length = bytes[at + 4].toInt() and 0xff
            if (length < 7) return null
            val flags = bytes[at + 5].toInt() and 0xff
            if (flags and 0x10 == 0) return null
            return ((bytes[at + 6].toLong() and 0xff) shl 25) or
                ((bytes[at + 7].toLong() and 0xff) shl 17) or
                ((bytes[at + 8].toLong() and 0xff) shl 9) or
                ((bytes[at + 9].toLong() and 0xff) shl 1) or
                ((bytes[at + 10].toLong() and 0xff) shr 7)
        }

        /** Milliseconds between two times, allowing for the counter to start again once a day. */
        fun millis(from: Long, to: Long): Long = Math.floorMod(to - from, WRAP) / 90L

        /** Whether [to] can't have come right after [from] on the same clock: it is earlier, or much later. */
        fun jumps(from: Long, to: Long): Boolean = millis(from, to) > MAX_STEP_MILLIS
    }
}
