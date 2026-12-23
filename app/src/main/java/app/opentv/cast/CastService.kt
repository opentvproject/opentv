/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.opentv.MainActivity
import app.opentv.R
import app.opentv.core.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps a cast alive while the phone is doing something else.
 *
 * While the phone is passing a stream on to the television it must not doze or let the Wi-Fi
 * sleep, or the picture stops a minute after the screen goes dark. This service holds both
 * awake and puts up the notification Android asks for, with a way to stop the cast from it.
 */
class CastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = build(getString(R.string.cast_notification_connecting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        hold()
        val manager = ServiceLocator.get(applicationContext).castManager
        scope.launch {
            manager.state.collect { state ->
                val text = when (state) {
                    is CastState.Connecting -> getString(R.string.cast_connecting_to, state.device.name)
                    is CastState.Casting -> getString(R.string.cast_casting_to, state.title, state.device.name)
                    else -> null
                }
                if (text != null) getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, build(text))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_CAST -> ServiceLocator.get(applicationContext).castManager.stop()
            // Only if nothing has asked for the service since: changing channel ends one cast and
            // begins the next in the same breath, and that must not take the service down.
            ACTION_END -> if (stopSelfResult(startId)) stopForegroundCompat()
            else -> hold()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        release()
        scope.cancel()
        super.onDestroy()
    }

    private fun hold() {
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opentv:cast")
                ?.apply { setReferenceCounted(false); acquire(MAX_HOLD_MILLIS) }
        }
        if (wifiLock == null) {
            @Suppress("DEPRECATION") // The low-latency mode that replaces it only works with the screen on.
            wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "opentv:cast")
                ?.apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun release() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }

    private fun build(text: String): Notification {
        val immutable = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), immutable)
        val stop = PendingIntent.getService(this, 1, Intent(this, CastService::class.java).setAction(ACTION_STOP_CAST), immutable)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_opentv_logo)
            .setContentTitle(getString(R.string.cast_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.cast_stop), stop)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.cast_title), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "cast"
        private const val NOTIFICATION_ID = 4310
        private const val ACTION_STOP_CAST = "app.opentv.cast.STOP_CAST"
        private const val ACTION_END = "app.opentv.cast.END"
        private const val MAX_HOLD_MILLIS = 8 * 60 * 60 * 1000L

        // Whether a cast has asked for the service and not yet let it go.
        @Volatile private var wanted = false

        fun start(context: Context) {
            wanted = true
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CastService::class.java)) }
        }

        fun stop(context: Context) {
            // Asking a service that is not running to end would start it just to end it.
            if (!wanted) return
            wanted = false
            runCatching { context.startService(Intent(context, CastService::class.java).setAction(ACTION_END)) }
        }
    }
}
