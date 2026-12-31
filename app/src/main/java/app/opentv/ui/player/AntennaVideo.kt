/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.database.ContentObserver
import android.media.tv.TvContentRating
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvView
import android.media.tv.TvTrackInfo
import app.opentv.data.antenna.StationMap
import app.opentv.data.antenna.TerrestrialChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.core.findActivity
import app.opentv.data.antenna.Antenna
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import app.opentv.player.SoundKeeper
import app.opentv.player.StreamsInUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * [SOUND] is a radio station: there is something to hear, but never a picture. [GONE] is a channel Android doesn't have, or
 * doesn't let the app see: the stick is out, a scan is on or didn't find it again, it is locked on the TV.
 */
private enum class Signal {
    WAITING, PLAYING, SOUND, BLOCKED, WEAK, GONE, UNAVAILABLE;

    val on get() = this == PLAYING || this == SOUND
}

/** How long until a tuner that didn't answer is asked again. */
private const val ASK_AGAIN_MILLIS = 5_000L

/**
 * How loud a tuner's channel may be. As with every other channel, the music of another app stops when it is put on, and it
 * is silent itself while another app has the sound.
 */
@Composable
private fun loudnessOf(heard: Boolean): Float {
    val sound = ServiceLocator.get(LocalContext.current).sound
    var allowed by remember { mutableFloatStateOf(1f) }
    if (heard) {
        DisposableEffect(Unit) {
            val voice = object : SoundKeeper.Voice {
                // It has no pause, so its picture goes on.
                override val pauses = false
                override fun setLoudness(loudness: Float) { allowed = loudness }
                override fun onTaken() = Unit
                override fun onBack() = Unit
            }
            sound.start(voice)
            onDispose { sound.stop(voice) }
        }
    }
    return if (heard) allowed else 0f
}

/** Only the visible destination holds a tuner. Keep remote and accessibility focus on OpenTV. */
@Composable
internal fun AntennaVideo(
    channel: Channel,
    audible: Boolean,
    candidate: TerrestrialChannel? = null,
    onChecked: ((TerrestrialChannel?) -> Unit)? = null,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.STARTED)) return
    val context = LocalContext.current
    key(channel.id, channel.streamUrl) {
        // A tuner whose app went away leaves its last picture in the view, and nobody can draw there any more.
        // So every try gets a view of its own.
        var attempt by remember { mutableIntStateOf(0) }
        val view = remember(context, channel.streamId, attempt) {
            tunerView(context, channel.streamId).apply {
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        }
        var signal by remember { mutableStateOf(Signal.WAITING) }
        var revision by remember { mutableIntStateOf(0) }
        var hints by remember { mutableStateOf("" to "") }
        var tuned by remember { mutableStateOf(false) }
        var used by remember(view) { mutableStateOf(false) }
        fun lost(how: Signal = Signal.UNAVAILABLE) {
            tuned = false
            signal = how
        }
        val volume by rememberUpdatedState(loudnessOf(heard = audible && (signal.on || signal == Signal.WAITING)))
        // Lite mode waits for tuner playback as well as network streams.
        if (signal.on) {
            DisposableEffect(view) {
                StreamsInUse.set(view, channel.streamUrl)
                onDispose { StreamsInUse.set(view, null) }
            }
        }
        DisposableEffect(view) {
            val idleGuide = (context.findActivity() as? app.opentv.MainActivity)?.idleGuide
            idleGuide?.viewer(true)
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { revision++ }
            }
            runCatching { context.contentResolver.registerContentObserver(TvContract.Channels.CONTENT_URI, true, observer) }
            view.setCallback(object : TvView.TvInputCallback() {
                override fun onTracksChanged(inputId: String, tracks: List<TvTrackInfo>) {
                    if (candidate != null && inputId == candidate.input) {
                        hints = StationMap.hints(tracks.mapNotNull { it.extra })
                    }
                }
                override fun onConnectionFailed(inputId: String) { lost() }
                override fun onDisconnected(inputId: String) { lost() }
                override fun onVideoAvailable(inputId: String) {
                    if (signal != Signal.BLOCKED) signal = Signal.PLAYING
                }
                override fun onVideoUnavailable(inputId: String, reason: Int) {
                    if (signal != Signal.BLOCKED) signal = when (reason) {
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING,
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING -> Signal.WAITING
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY -> Signal.SOUND
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL -> Signal.WEAK
                        else -> Signal.UNAVAILABLE
                    }
                }
                override fun onContentBlocked(inputId: String, rating: TvContentRating) { signal = Signal.BLOCKED }
                override fun onContentAllowed(inputId: String) {
                    if (signal == Signal.BLOCKED) signal = Signal.PLAYING
                }
            })
            onDispose {
                context.contentResolver.unregisterContentObserver(observer)
                idleGuide?.viewer(false)
                view.setCallback(null)
                view.reset()
            }
        }
        LaunchedEffect(view, revision) {
            try {
                val station = if (candidate == null) Antenna.resolve(context, channel) else withContext(Dispatchers.IO) {
                    StationMap.candidates(context, Antenna.tuners(context), candidate).singleOrNull()?.station
                        ?.takeIf { it.key == candidate.key }
                }
                if (station == null) {
                    view.reset()
                    lost(Signal.GONE)
                } else if (!tuned && used) {
                    attempt++
                } else if (!tuned) {
                    signal = Signal.WAITING
                    view.setStreamVolume(volume)
                    used = true
                    view.tune(station.input, station.uri)
                    tuned = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                view.reset()
                lost()
            }
        }
        // It may be busy with a recording, or its stick was pulled out and is plugged in again.
        if (candidate == null) {
            LaunchedEffect(signal, tuned, revision) {
                if (!tuned && (signal == Signal.UNAVAILABLE || signal == Signal.GONE)) {
                    delay(ASK_AGAIN_MILLIS)
                    revision++
                }
            }
        }
        if (onChecked != null && candidate != null) {
            LaunchedEffect(signal, hints) {
                when (signal) {
                    Signal.PLAYING -> {
                        // Give late track metadata and content ratings time to arrive.
                        delay(1200)
                        onChecked(candidate.copy(name = hints.first, number = hints.second))
                    }
                    Signal.WAITING -> Unit
                    else -> onChecked(null)
                }
            }
        }
        LaunchedEffect(signal) {
            if (signal == Signal.WAITING) {
                delay(15_000)
                signal = Signal.UNAVAILABLE
            }
        }
        LaunchedEffect(view, volume) { view.setStreamVolume(volume) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // The picture lies behind the window and shows through a hole in it. Without the clip, the hole would
            // take everything along that was drawn before: the list beside it, the headline above it.
            key(view) { AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().clipToBounds()) }
            when (signal) {
                Signal.WAITING -> CircularProgressIndicator()
                Signal.PLAYING -> Unit
                else -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Text(when (signal) {
                        Signal.SOUND -> channel.shownName
                        Signal.BLOCKED -> stringResource(R.string.channel_locked_title, channel.shownName)
                        Signal.WEAK -> stringResource(R.string.tuner_weak)
                        Signal.GONE -> stringResource(R.string.tuner_gone)
                        else -> stringResource(R.string.tuner_no_picture)
                    }, Modifier.padding(16.dp), color = Color.White, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
