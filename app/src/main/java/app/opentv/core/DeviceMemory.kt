/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.app.ActivityManager
import android.content.Context

/** How much memory a device has, which decides more than anything else what it can do at once. */
object DeviceMemory {
    /** All of it, in megabytes. Zero if the device doesn't say. */
    fun totalMb(context: Context): Long {
        val memory = ActivityManager.MemoryInfo().also { manager(context)?.getMemoryInfo(it) }
        return memory.totalMem / (1024L * 1024L)
    }

    /** What Android itself counts among the small devices: Android Go, and the cheapest sticks. */
    fun isLowRam(context: Context): Boolean = manager(context)?.isLowRamDevice == true

    /** Whether it is so little that the app starts in Lite mode, see [AppSettings.liteMode]. */
    fun isShort(isLowRam: Boolean, totalMb: Long): Boolean = isLowRam || totalMb in 1 until SHORT_MB

    fun isShort(context: Context): Boolean = isShort(isLowRam(context), totalMb(context))

    private fun manager(context: Context) = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

    /** Sticks sold with 1 or 1.5 GB stay under this. Those with 2 GB say about 1,900. */
    private const val SHORT_MB = 1_600L
}
