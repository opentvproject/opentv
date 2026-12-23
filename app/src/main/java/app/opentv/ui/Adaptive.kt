/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.opentv.core.findActivity

/** Below this width the TV layout (side rail, time grid, side-by-side panes) no longer fits. */
const val COMPACT_WIDTH_DP = 600

/**
 * True on a narrow window — a phone held upright, or a slim split-screen pane. Screens use it to
 * swap their ten-foot layout for a single-column, touch-first one. A TV, a tablet and a phone on
 * its side all stay on the wide layout, so nothing changes for a remote.
 */
@Composable
fun isCompactWidth(): Boolean = LocalConfiguration.current.screenWidthDp < COMPACT_WIDTH_DP

/**
 * Turns a phone on its side for as long as a full-screen player is on screen, and hands rotation
 * back when it leaves — video is 16:9, and a portrait player wastes two thirds of the display.
 * Either landscape way up, following the sensor. Tablets and TVs are left alone: a tablet is fine
 * to watch in whichever way it is being held.
 *
 * Counted, so one full-screen screen can follow another (player to multiview): the screen being
 * left lets go after the new one has taken hold, and only the last one out hands rotation back.
 */
@Composable
fun LandscapeOnPhones() {
    val activity = LocalContext.current.findActivity() ?: return
    val isPhone = LocalConfiguration.current.smallestScreenWidthDp < COMPACT_WIDTH_DP
    DisposableEffect(activity, isPhone) {
        if (isPhone) {
            landscapeHolders.hold(activity)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            if (isPhone && landscapeHolders.release(activity)) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            }
        }
    }
}

/** How many screens of each activity currently want something; touched on the main thread only. */
private class Holders {
    private val counts = java.util.WeakHashMap<Activity, Int>()

    fun hold(activity: Activity) {
        counts[activity] = (counts[activity] ?: 0) + 1
    }

    /** True when that was the last one. */
    fun release(activity: Activity): Boolean {
        val left = (counts[activity] ?: 1) - 1
        if (left <= 0) counts.remove(activity) else counts[activity] = left
        return left <= 0
    }
}

private val landscapeHolders = Holders()
private val hiddenBarsHolders = Holders()

/** Whether Android has bars of its own on this device, be they hidden right now or not. A TV has none. */
@Composable
fun hasSystemBars(): Boolean {
    val insets = ViewCompat.getRootWindowInsets(LocalView.current) ?: return true
    return insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars()) != Insets.NONE
}

/**
 * Hides the status bar and the navigation bar for as long as a full-screen player is on screen,
 * and puts them back when it leaves. A swipe from the edge brings them back for a moment, so the
 * phone's own Back and Home stay within reach. A TV has no system bars, so nothing changes there.
 * Counted like [LandscapeOnPhones].
 */
@Composable
fun HideSystemBars() {
    val activity = LocalContext.current.findActivity() ?: return
    val window = activity.window ?: return
    val view = LocalView.current
    DisposableEffect(window, view) {
        val bars = WindowCompat.getInsetsController(window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hiddenBarsHolders.hold(activity)
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            if (hiddenBarsHolders.release(activity)) bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
