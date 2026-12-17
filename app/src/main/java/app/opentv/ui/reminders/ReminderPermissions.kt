/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.reminders

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * The two permissions a reminder depends on, asked for at the moment they matter.
 *
 * - **Notifications** (Android 13+) are a runtime permission. Without them a reminder that goes
 *   off while the app is closed makes no sound and no banner. Asked when a reminder is booked —
 *   the viewer has just said they want to be told — never at launch.
 * - **Exact alarms** (Android 12+) can be withdrawn by the user or, on the Play build, start
 *   withdrawn. Without them the reminder still rings, just up to several minutes late, so this is
 *   offered from settings rather than demanded.
 */
object ReminderPermissions {

    fun notificationsAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun exactAlarmsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    /**
     * Opens the system page for exact alarms. Many TV builds leave that page out, so the app's
     * own details page is the fallback, and a box with neither just returns false.
     */
    fun openExactAlarmSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val pkg = "package:${context.packageName}".toUri()
        val attempts = listOf(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg),
        )
        return attempts.any { intent ->
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
    }
}

/**
 * Returns a function that asks for the notification permission if it is missing and the system
 * will still show the prompt. Safe to call on every booking: once answered it does nothing.
 */
@Composable
fun rememberNotificationPermissionAsker(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !ReminderPermissions.notificationsAllowed(context)
        ) {
            runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
}
