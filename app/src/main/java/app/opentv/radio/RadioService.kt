/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import app.opentv.MainActivity
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.core.isTelevisionDevice
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the app running while the radio plays with the screen off or another app in front, and hands
 * the radio to Android's media controls: the notification, the lock screen, headset and car buttons.
 *
 * It is a mirror. What is shown comes from [RadioSession] and every button goes back to it; when the
 * radio goes off, the service ends.
 */
@OptIn(UnstableApi::class)
class RadioService : MediaSessionService() {
    private lateinit var radio: RadioSession
    private lateinit var player: RadioMediaPlayer
    private var session: MediaSession? = null

    // Not the "immediate" kind: the radio can be switched off from one of the session's own calls, and
    // the session must not be taken down in the middle of it.
    private val scope = MainScope()
    private val artwork = MutableStateFlow<ByteArray?>(null)

    /**
     * A television in standby has no sound either, and the station would hold the provider's one
     * connection all night. A phone's screen goes dark while someone is listening, so there it plays on.
     */
    private val standby = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = radio.stop()
    }
    private var watchingForStandby = false

    override fun onCreate() {
        super.onCreate()
        radio = ServiceLocator.get(this).radio
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setNotificationId(NOTIFICATION_ID)
                .setChannelId("radio")
                .setChannelName(R.string.radio_title)
                .build()
                .apply { setSmallIcon(R.drawable.ic_opentv_logo) },
        )
        setListener(object : Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                Log.w(TAG, "Android refused the radio its foreground service")
            }
        })
        player = RadioMediaPlayer(radio).apply { show(radio.state.value, null) }
        session = MediaSession.Builder(this, player)
            .setId("radio")
            .setCallback(Buttons())
            .setSessionActivity(openRadioScreen())
            .setMediaButtonPreferences(listOf(stopButton()))
            .build()
            .also(::addSession)
        if (isTelevisionDevice()) {
            // Sent when the device goes to sleep. A screensaver doesn't count.
            ContextCompat.registerReceiver(
                this, standby, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            watchingForStandby = true
        }
        scope.launch {
            radio.state.map { it?.station?.logoUrl }.distinctUntilChanged().collectLatest { url ->
                artwork.value = null
                artwork.value = url?.let { pictureAt(it) }
            }
        }
        scope.launch {
            combine(radio.state, artwork, ::Pair).collect { (state, picture) ->
                player.show(state, picture)
                if (state == null) stopSelf()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Nothing to come back to after the system has ended the app: the station would start by itself. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    /** The app was swiped away: a radio that is playing goes on, any other ends here. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (radio.state.value?.wantsSound != true) radio.stop()
    }

    override fun onDestroy() {
        if (watchingForStandby) unregisterReceiver(standby)
        scope.cancel()
        session?.release()
        session = null
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    private inner class Buttons : MediaSession.Callback {
        /** An app that Android doesn't trust with the media controls may see what is on, and no more. */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val answer = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            if (controller.isTrusted) {
                answer.setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(STOP).build(),
                )
            }
            return answer.build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand == STOP) radio.stop()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /** A command of our own: the system's controls show no button for the ordinary "stop". */
    private fun stopButton(): CommandButton =
        CommandButton.Builder(CommandButton.ICON_STOP)
            .setSessionCommand(STOP)
            .setDisplayName(getString(R.string.radio_switch_off))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    private fun openRadioScreen(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_RADIO)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * The station's logo as a picture rather than an address. The controls belong to the system and
     * other apps can read them, and a logo's address often names the provider or its login.
     */
    private suspend fun pictureAt(url: String): ByteArray? = withContext(Dispatchers.IO) {
        val request = ImageRequest.Builder(this@RadioService)
            .data(url).size(ARTWORK_PIXELS).allowHardware(false).build()
        val bitmap = SingletonImageLoader.get(this@RadioService).execute(request).image?.toBitmap()
            ?: return@withContext null
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    companion object {
        private const val TAG = "RadioService"
        private const val NOTIFICATION_ID = 4320
        private const val ARTWORK_PIXELS = 320
        private val STOP = SessionCommand("app.opentv.radio.STOP", Bundle.EMPTY)

        /**
         * Asked for each time sound starts. The first time the app is in front, as Android wants it for a
         * start like this; later the service is there already, or the radio does without it.
         */
        fun start(context: Context) {
            runCatching { context.startService(Intent(context, RadioService::class.java)) }
                .onFailure { Log.w(TAG, "Android would not start the radio's service", it) }
        }
    }
}
