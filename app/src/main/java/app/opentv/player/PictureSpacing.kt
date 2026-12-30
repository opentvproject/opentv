/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display

/**
 * Sees to it that every picture gets a refresh of the screen to itself (issue #156).
 *
 * Media3 moves each picture to the refresh nearest to its time, and leaves out one whose refresh the picture
 * before it already has. That's right for a film with more pictures than the screen can show. But Amlogic's
 * decoders, which many TV boxes have, make two pictures out of each interlaced one and don't space them evenly:
 * on a Chromecast with Google TV the second of a European channel comes 16 ms after the first, where 20 would be
 * right. So time and again both landed on one refresh, and the next refresh had nothing new. The channel
 * stuttered, and not a single picture was counted as dropped.
 *
 * Here such a picture takes the refresh after its own. It never moves further than that, so the picture stays
 * with the sound, and with more pictures than refreshes the surplus is still left out.
 */
internal class PictureSpacing {
    private var last: Long? = null
    private var leftOut = false

    /** Another place in the stream: what was shown before has no say in what comes now. */
    fun startAfresh() {
        last = null
        leftOut = false
    }

    /**
     * When to show the picture that Media3 would show [at], or null to leave it out. [refresh] is the time from
     * one refresh to the next, zero if nobody knows. All in nanoseconds.
     */
    fun place(at: Long, refresh: Long): Long? {
        // How far beyond this picture's own refresh the taken ones go. Halves of a refresh decide, because the
        // device doesn't say exactly when it refreshes.
        val taken = last?.let { it - at }
        val placed = when {
            taken == null -> at
            refresh <= 0 -> at.takeIf { taken != 0L }
            taken <= -refresh / 2 -> at
            taken <= refresh / 2 -> at + refresh
            // Never two in a row: the first picture on another surface has to be shown at once, and until one is
            // shown Media3 hands over all it has.
            taken < refresh + refresh / 2 && !leftOut -> null
            // Further ahead than this class ever gets: time went back, so this is a new start.
            else -> at
        }
        leftOut = placed == null
        if (placed != null) last = placed
        return placed
    }
}

/** The time between two refreshes of the screen. A TV that follows the frame rate of a channel changes it on the way. */
internal class ScreenRefresh(context: Context, private val clock: () -> Long = System::nanoTime) {
    private val displays = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private var asked: Long? = null
    private var nanos = 0L

    /** In nanoseconds, zero if the device doesn't say, or says what no screen does. */
    fun nanos(): Long {
        val now = clock()
        if (asked.let { it == null || now - it >= ASK_AGAIN_NANOS }) {
            asked = now
            val rate = displays?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
            nanos = if (rate >= SLOWEST_SCREEN) (1e9 / rate).toLong() else 0L
        }
        return nanos
    }

    private companion object {
        const val ASK_AGAIN_NANOS = 1_000_000_000L

        /** Refreshes a second. The slowest a TV has is 23.976, for films. */
        const val SLOWEST_SCREEN = 20f
    }
}
