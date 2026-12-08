/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

/**
 * A size setting held as a whole percentage: 100 is the app's own sizing. Used for the
 * overall interface size and, separately, for the guide.
 */
object SizePercent {
    const val MIN = 70
    const val MAX = 130
    const val DEFAULT = 100
    const val STEP = 5

    fun clamp(percent: Int): Int = percent.coerceIn(MIN, MAX)

    /**
     * The next value one press away, on the [STEP] grid. A value off the grid (92, from the
     * old Compact option) moves to the nearest grid line in that direction, not past it.
     */
    fun stepped(percent: Int, up: Boolean): Int {
        val next = if (up) Math.floorDiv(percent, STEP) * STEP + STEP
        else Math.floorDiv(percent + STEP - 1, STEP) * STEP - STEP
        return clamp(next)
    }

    /** The percentage an old four-option interface size stood for; null if it is not one. */
    fun fromLegacyScale(name: String?): Int? = when (name) {
        "SMALL" -> 85
        "COMPACT" -> 92
        "RECOMMENDED" -> 100
        "LARGE" -> 115
        else -> null
    }

    fun factor(percent: Int): Float = clamp(percent) / 100f
}
