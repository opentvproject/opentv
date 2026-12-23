/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.player.TsClock

/**
 * Makes one stream without a seam out of the pieces of a channel.
 *
 * A channel breaks off and is opened again, or its encoder starts anew, and the clock in it jumps. A
 * playlist can say so. A television that has DLNA gets a single stream with nowhere to say it, and
 * many then stand still until the old time comes round, which may be never. So the times in what
 * comes after a break are moved on to where the last piece left off, and the packets are counted on.
 *
 * One of these belongs to one stream, from its first piece to its last.
 */
internal class TsSplice {
    /** What is added to every time, on the stream's own clock of 90 000 a second. */
    private var shift = 0L

    /** Where the clock came to in what the television has had, and the last picture or sound in it. */
    private var clockEnd: Long? = null
    private var shownEnd: Long? = null

    /** The last count that was given to each kind of packet, and what is added to those that come in. */
    private val counted = IntArray(PIDS) { -1 }
    private val countShift = IntArray(PIDS)
    private var recounting = false

    /** [bytes] as they go on from the last ones. With [broken] they don't do so by themselves. */
    fun join(bytes: ByteArray, broken: Boolean): ByteArray {
        val times = Times(bytes)
        val isSeam = broken && (clockEnd != null || shownEnd != null)
        if (isSeam) {
            val byClock = clockEnd?.let { end -> times.firstClock?.let { ahead(it, end) } }
            val byPicture = shownEnd?.let { end -> times.firstShown?.let { ahead(it, end) } }
            // The larger one, so that neither of the two ever goes back.
            shift = when {
                byClock == null -> byPicture ?: shift
                byPicture == null -> byClock
                else -> maxOf(byClock, byPicture)
            }
            recounting = true
        }
        clockEnd = times.lastClock?.let { wrap(it + shift + STEP) } ?: clockEnd
        shownEnd = times.lastShown?.let { wrap(it + shift + STEP) } ?: shownEnd
        return recount(bytes, isSeam)
    }

    /** Copies only if there is something to change. */
    private fun recount(bytes: ByteArray, isSeam: Boolean): ByteArray {
        val out = if (recounting) bytes.copyOf() else bytes
        val met = if (isSeam) BooleanArray(PIDS) else null
        var o = 0
        while (o + PACKET <= bytes.size) {
            val pid = pidOf(bytes, o)
            val hasPayload = bytes[o + 3].toInt() and 0x10 != 0
            var count = bytes[o + 3].toInt() and 0x0F
            if (recounting && pid != PADDING) {
                if (met != null && !met[pid]) {
                    met[pid] = true
                    // Only packets that carry something are counted.
                    countShift[pid] = if (counted[pid] < 0) 0 else counted[pid] + (if (hasPayload) 1 else 0) - count
                }
                count = (count + countShift[pid]) and 0x0F
                out[o + 3] = ((bytes[o + 3].toInt() and 0xF0) or count).toByte()
                moveTimes(out, o, isSeam)
            }
            if (hasPayload) counted[pid] = count
            o += PACKET
        }
        return out
    }

    private fun moveTimes(b: ByteArray, o: Int, isSeam: Boolean) {
        TsClock.timeIn(b, o)?.let { time ->
            val moved = wrap(time + shift)
            b[o + 6] = (moved ushr 25).toByte()
            b[o + 7] = (moved ushr 17).toByte()
            b[o + 8] = (moved ushr 9).toByte()
            b[o + 9] = (moved ushr 1).toByte()
            b[o + 10] = (((moved and 1) shl 7).toInt() or (b[o + 10].toInt() and 0x7F)).toByte()
        }
        // The provider's own word that there is a seam here isn't true any more.
        val hasAdaptation = b[o + 3].toInt() and 0x20 != 0
        if (isSeam && hasAdaptation && b[o + 4].toInt() != 0) b[o + 5] = (b[o + 5].toInt() and 0x7F).toByte()

        val at = stampAt(b, o) ?: return
        writeStamp(b, at, wrap(readStamp(b, at) + shift))
        if (b[at - 2].toInt() and 0x40 != 0 && at + 2 * STAMP <= o + PACKET) writeStamp(b, at + STAMP, wrap(readStamp(b, at + STAMP) + shift))
    }

    /** The times in one piece, as they came in. */
    private class Times(b: ByteArray) {
        var firstClock: Long? = null
        var lastClock: Long? = null
        var firstShown: Long? = null
        var lastShown: Long? = null

        init {
            val clock = TsClock()
            var o = 0
            while (o + PACKET <= b.size) {
                clock.read(b, o)?.let {
                    if (firstClock == null) firstClock = it
                    lastClock = it
                }
                stampAt(b, o)?.let { at ->
                    // Pictures don't come in the order in which they are shown.
                    val shown = readStamp(b, at)
                    if (firstShown.let { it == null || ahead(shown, it) > 0 }) firstShown = shown
                    if (lastShown.let { it == null || ahead(it, shown) > 0 }) lastShown = shown
                }
                o += PACKET
            }
        }
    }

    private companion object {
        const val PACKET = 188
        const val PIDS = 8192
        const val PADDING = 0x1FFF
        const val STAMP = 5
        const val WRAP = 1L shl 33

        /** One picture further on, or two: exactly how much makes no difference to anybody. */
        const val STEP = 3_600L

        fun wrap(time: Long): Long = Math.floorMod(time, WRAP)

        /** How far [to] is after [from]; less than nothing if it is before it. The count starts again once a day. */
        fun ahead(from: Long, to: Long): Long = Math.floorMod(to - from + WRAP / 2, WRAP) - WRAP / 2

        fun pidOf(b: ByteArray, o: Int): Int = ((b[o + 1].toInt() and 0x1F) shl 8) or (b[o + 2].toInt() and 0xFF)

        /** Where in the packet at [o] it says when what begins there is to be shown, if it says so. */
        fun stampAt(b: ByteArray, o: Int): Int? {
            val control = b[o + 3].toInt()
            // Something begins in it, it isn't encrypted, and there is something in it.
            if (b[o + 1].toInt() and 0x40 == 0 || control and 0xC0 != 0 || control and 0x10 == 0) return null
            val p = o + 4 + if (control and 0x20 != 0) 1 + (b[o + 4].toInt() and 0xFF) else 0
            if (p + 9 + STAMP > o + PACKET) return null
            if (b[p].toInt() != 0 || b[p + 1].toInt() != 0 || b[p + 2].toInt() != 1) return null
            // Sound, pictures and what goes with them; the rest has no such header.
            val kind = b[p + 3].toInt() and 0xFF
            if (kind != 0xBD && kind !in 0xC0..0xEF && kind != 0xFD) return null
            return if (b[p + 7].toInt() and 0x80 != 0) p + 9 else null
        }

        fun readStamp(b: ByteArray, at: Int): Long =
            ((b[at].toLong() and 0x0E) shl 29) or
                ((b[at + 1].toLong() and 0xFF) shl 22) or
                ((b[at + 2].toLong() and 0xFE) shl 14) or
                ((b[at + 3].toLong() and 0xFF) shl 7) or
                ((b[at + 4].toLong() and 0xFE) shr 1)

        fun writeStamp(b: ByteArray, at: Int, time: Long) {
            b[at] = ((b[at].toInt() and 0xF1) or ((time ushr 29).toInt() and 0x0E)).toByte()
            b[at + 1] = (time ushr 22).toByte()
            b[at + 2] = (((time ushr 14).toInt() and 0xFE) or 1).toByte()
            b[at + 3] = (time ushr 7).toByte()
            b[at + 4] = (((time shl 1).toInt() and 0xFE) or 1).toByte()
        }
    }
}
