/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.os.SystemClock
import kotlinx.coroutines.delay

/**
 * The app's first seconds. To have an app open sooner, Android doesn't clear away any memory that it is done with
 * for the first two. Going through the names of tens of thousands of channels leaves hundreds of MB lying about in
 * that time, more than a small device has. So work of that kind waits for it to be over. (#236)
 */
internal object StartOfApp {
    /** When it was, by [SystemClock.elapsedRealtime]. */
    @Volatile var at: Long? = null

    /** Returns when it is over, which is at once if the app has been open for longer. */
    suspend fun isOver() {
        val start = at ?: return
        delay(start + LASTS_MILLIS - SystemClock.elapsedRealtime())
    }

    /** With a second to spare for the clearing up. */
    const val LASTS_MILLIS = 3_000L
}
