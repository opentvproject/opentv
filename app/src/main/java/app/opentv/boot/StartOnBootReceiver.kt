/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import app.opentv.MainActivity
import app.opentv.core.AppSettings
import app.opentv.core.isTelevisionDevice

/**
 * Opens OpenTV when the television finishes starting up, for a box that is only ever used for TV.
 *
 * Off unless the viewer switches it on (Settings → Live TV), and only on a television: a phone
 * that opened an app by itself after every restart would be behaving like malware.
 *
 * ## The Android 10 catch
 *
 * From Android 10 an app may not open a screen from the background, and a boot broadcast is the
 * background. The one exemption available to an ordinary app is "Display over other apps"; with
 * it granted the start goes through. Without it, Android drops the start silently — so the
 * settings screen shows whether it is granted and offers the system page, instead of a switch
 * that seems to do nothing. See [canStartFromBackground].
 */
class StartOnBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!shouldStart(context)) return
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        runCatching { context.startActivity(launch) }
            .onFailure { Log.w(TAG, "Could not open on boot: ${it.message}") }
    }

    companion object {
        private const val TAG = "StartOnBoot"

        fun shouldStart(context: Context): Boolean =
            AppSettings.get(context).startOnBoot.value &&
                context.isTelevisionDevice() &&
                canStartFromBackground(context)

        /** Whether Android will let a boot broadcast open the app (see the class notes). */
        fun canStartFromBackground(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)

        /** Opens the system page for "Display over other apps", where the box has one. */
        fun openOverlaySettings(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(intent) }.isSuccess
        }
    }
}
