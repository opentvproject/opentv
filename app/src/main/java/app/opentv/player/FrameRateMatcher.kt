/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Picks the display mode that shows a video's frame rate without judder.
 *
 * A 25 fps European broadcast on a 60 Hz screen has to show some frames for two refreshes and
 * some for three, and smooth pans stutter. On a refresh rate that is a whole multiple of the frame
 * rate — 25 on 50 Hz, 23.976 on 23.976 Hz — every frame is shown for the same time.
 *
 * Only modes at the current resolution are considered: a resolution change is a much longer and
 * more disruptive switch than a refresh change, and the player scales either way.
 */
object FrameRateMatcher {

    data class Mode(val id: Int, val width: Int, val height: Int, val refreshRate: Float)

    /**
     * The mode to switch to for [frameRate], or null to stay on [current] — because it already
     * suits, because the rate is unknown, or because no mode at this resolution does better.
     */
    fun pick(modes: List<Mode>, current: Mode, frameRate: Float): Mode? {
        if (frameRate.isNaN() || frameRate < MIN_FPS || frameRate > MAX_FPS) return null
        if (multipleOf(current.refreshRate, frameRate) != null) return null
        val candidates = modes.filter {
            it.width == current.width && it.height == current.height && multipleOf(it.refreshRate, frameRate) != null
        }
        if (candidates.isEmpty()) return null
        val film = frameRate < FILM_MAX_FPS
        return candidates.minByOrNull { mode ->
            val k = multipleOf(mode.refreshRate, frameRate)!!
            when {
                // Film is best at its own rate (the TV's 24p mode), when the TV has it.
                film && k == 1 -> 0
                // Otherwise the lowest refresh that isn't a flickery 25/30 Hz.
                mode.refreshRate >= MIN_COMFORTABLE_HZ -> 10 + k
                else -> 100 + k
            }
        }
    }

    /** The whole number of refreshes per frame when [refreshRate] is a clean multiple of [frameRate]. */
    fun multipleOf(refreshRate: Float, frameRate: Float): Int? {
        if (refreshRate <= 0f || frameRate <= 0f) return null
        val k = (refreshRate / frameRate).roundToInt()
        if (k < 1) return null
        // 60 Hz is not a multiple of 29.97: a frame dropped every 16 seconds is still a judder.
        return k.takeIf { abs(refreshRate - k * frameRate) / refreshRate < TOLERANCE }
    }

    private const val TOLERANCE = 0.0005f
    private const val MIN_FPS = 10f
    private const val MAX_FPS = 121f
    private const val FILM_MAX_FPS = 24.5f
    private const val MIN_COMFORTABLE_HZ = 47f
}
