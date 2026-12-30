/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/**
 * A tile plays continuously. Refilling only at five seconds leaves little room for
 * consecutive four-second HLS segments that each take longer than that to arrive.
 * Keep loading sooner and wait for a little over a segment after a stall.
 *
 * Divide the target by pool capacity, not the current layout. Adding another tile
 * should not require releasing a player or discarding what it has buffered.
 * Media3's byte target is a loading threshold, not a hard limit on process memory.
 */
internal class MultiviewBuffer private constructor(val targetBytes: Int) {
    val minMillis = 14_000
    val maxMillis = 20_000
    val startMillis = 3_000
    val resumeMillis = 5_000

    companion object {
        private const val MAX_TILE_BYTES = 24 * 1024 * 1024

        fun forPool(slots: Int, heapBytes: Long): MultiviewBuffer? {
            if (slots <= 0) return null
            // Leave at least two thirds of the Java heap outside the forward-buffer targets.
            val perTile = heapBytes / 3 / slots
            return MultiviewBuffer(perTile.coerceIn(1L, MAX_TILE_BYTES.toLong()).toInt())
        }
    }
}
