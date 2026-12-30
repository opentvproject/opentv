/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import android.os.Looper
import app.opentv.cast.CastManager
import org.robolectric.Shadows.shadowOf

/**
 * Ends what is on a television, and waits until that is done. Some of it is done on the main thread, which
 * stands still once a test is over. A cast that has only been told to stop may then go on asking its television
 * how things are, and what it asks ends up at whichever pretend server is given the same port next.
 */
fun CastManager.stopAndWait() {
    val ending = stop()
    val looper = shadowOf(Looper.getMainLooper())
    val deadline = System.nanoTime() + 15_000_000_000
    while (!ending.isCompleted) {
        check(System.nanoTime() < deadline) { "The cast was stopped, and never ended" }
        // One thing at a time: asked to idle, it goes on for as long as something turns on screen.
        if (looper.isIdle) Thread.sleep(5) else looper.runOneTask()
    }
}
