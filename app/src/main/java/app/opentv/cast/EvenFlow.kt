/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import kotlin.math.ceil

/**
 * Hands a channel to a television as evenly as it is watched.
 *
 * A channel comes in by the lump: its pieces are four seconds long, or ten, and then there is nothing
 * until the next one. A television that has several seconds in hand shouldn't mind, but there are those
 * that stop for a moment whenever nothing has come in for a while, however much they have. A Hisense A6
 * did so every other second with twelve seconds in hand, and not once when the same channel came in
 * small portions, each in its time.
 *
 * So the television is given [inHand] seconds to begin with, and from then on what it has shown
 * meanwhile. The rest waits here, and lasts until the next lump.
 */
internal class EvenFlow(
    private val inHand: Double,
    private val nanoTime: () -> Long = System::nanoTime,
    private val sleep: (millis: Long) -> Unit = Thread::sleep,
) {
    private var began = 0L
    private var given = 0.0

    /** How much the television has left of what it was given, if it has been playing all the while. */
    private val left: Double get() = if (given == 0.0) 0.0 else given - (nanoTime() - began) / NANOS

    /** It has shown everything. Given only what comes in from now on, it would stop at every lump. */
    val ranDry: Boolean get() = given > 0 && left <= 0

    /** There is enough again to begin with. */
    fun startOver() {
        given = 0.0
    }

    /**
     * Gives it one piece of the stream, which takes [seconds] to watch, in portions of whole packets.
     * With [hurry] it isn't held back, as when there is more waiting than there is room for.
     */
    fun give(bytes: ByteArray, seconds: Double, hurry: () -> Boolean = { false }, write: (from: Int, length: Int) -> Unit) {
        val portions = ceil(seconds / PORTION_SECONDS).toInt().coerceAtLeast(1)
        var from = 0
        for (n in 1..portions) {
            val to = if (n == portions) bytes.size else (bytes.size.toLong() * n / portions / PACKET * PACKET).toInt()
            while (left > inHand && !hurry()) sleep(((left - inHand) * 1000).toLong().coerceIn(1, LOOK_AGAIN_MILLIS))
            // What it gets early is that much more in hand. It isn't kept waiting for it afterwards.
            val early = left - inHand
            if (early > 0) began -= (early * NANOS).toLong()
            if (given == 0.0) began = nanoTime()
            if (to > from) write(from, to - from)
            given += seconds / portions
            from = to
        }
    }

    private companion object {
        const val NANOS = 1e9
        const val PACKET = 188
        const val PORTION_SECONDS = 0.1
        const val LOOK_AGAIN_MILLIS = 50L
    }
}
