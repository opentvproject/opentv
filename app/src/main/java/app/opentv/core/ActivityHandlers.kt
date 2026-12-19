/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import java.util.Locale

/**
 * Whether an activity that answers an intent will actually do something. Android TV builds
 * (Philips, TCL, many boxes) leave out the system file picker and answer its intents with
 * `com.android.tv.frameworkpackagestubs`, whose only job is to show "No application can handle
 * this action". Counting that as a handler is how a button ends up looking broken.
 */
fun isRealActivityHandler(packageName: String?, className: String?): Boolean {
    val pkg = packageName?.lowercase(Locale.ROOT).orEmpty()
    val name = className?.lowercase(Locale.ROOT).orEmpty()
    return pkg.isNotEmpty() &&
        !pkg.contains("frameworkpackagestubs") &&
        !pkg.contains("packagestubs") &&
        !name.endsWith(".stubactivity") &&
        !name.contains("stubs\$") &&
        !name.contains("unsupported")
}

/**
 * Whether any real (non-stub) activity answers [intent]. The intent's action needs a matching
 * `<queries>` entry in the manifest, or Android 11+ hides the handlers from this check.
 */
fun Context.hasRealActivityHandler(intent: Intent): Boolean {
    val matches = runCatching {
        packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
    }.getOrNull().orEmpty()
    return anyRealActivityHandler(matches)
}

/**
 * Whether [matches] holds a handler other than a stub. A list that holds only
 * `com.google.android.tv.frameworkpackagestubs/.Stubs$DocumentsStub` means "no picker".
 */
fun anyRealActivityHandler(matches: List<ResolveInfo>): Boolean =
    matches.any { isRealActivityHandler(it.activityInfo?.packageName, it.activityInfo?.name) }
