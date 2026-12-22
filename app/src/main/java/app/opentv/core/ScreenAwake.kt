/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import java.util.WeakHashMap

/**
 * Counts who wants the screen kept awake, so that it stays awake until the last of them lets go.
 *
 * Each playing screen used to set and clear the window's keep-awake flag for itself. Screens
 * overlap while one hands over to the next, and the one leaving cleared the flag after the one
 * arriving had set it: the picture carried on with nothing holding the screen, and the phone
 * dimmed or the box's screensaver came up mid-programme (issue #136).
 */
class AwakeCount {
    private var holders = 0

    /** True when this is the first holder: the screen should now be kept awake. */
    @Synchronized
    fun acquire(): Boolean = ++holders == 1

    /** True when that was the last holder: the screen may sleep again. */
    @Synchronized
    fun release(): Boolean {
        if (holders == 0) return false
        return --holders == 0
    }

    val held: Boolean @Synchronized get() = holders > 0
}

object ScreenAwake {
    private val counts = WeakHashMap<Window, AwakeCount>()

    @Synchronized
    private fun countFor(window: Window) = counts.getOrPut(window) { AwakeCount() }

    fun acquire(window: Window) {
        countFor(window).acquire()
        // Set every time, not just the first: cheap, and it puts the flag back if anything else cleared it.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The window flag is what stops a TV box's screensaver; the view flag is a second hold
        // for the builds where the window flag alone has not been enough.
        window.decorView.keepScreenOn = true
    }

    fun release(window: Window) {
        if (countFor(window).release()) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.decorView.keepScreenOn = false
        }
    }
}

/**
 * Keeps the screen awake for as long as this is on screen with [enabled] true. Any number of
 * screens may ask at once, in any order.
 */
@Composable
fun KeepScreenAwake(enabled: Boolean = true) {
    val window = LocalContext.current.findActivity()?.window
    DisposableEffect(window, enabled) {
        if (window != null && enabled) ScreenAwake.acquire(window)
        onDispose { if (window != null && enabled) ScreenAwake.release(window) }
    }
}
