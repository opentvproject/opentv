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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.opentv.R
import app.opentv.core.findActivity
import app.opentv.data.antenna.Antenna
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import app.opentv.player.StreamsInUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private enum class Signal { WAITING, PLAYING, BLOCKED, UNAVAILABLE }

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
        val view = remember(context, channel.streamId) {
            tunerView(context, channel.streamId).apply {
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        }
        var signal by remember { mutableStateOf(Signal.WAITING) }
        var revision by remember { mutableIntStateOf(0) }
        var hints by remember { mutableStateOf("" to "") }
        var tuned by remember { mutableStateOf(false) }
        // Lite mode waits for tuner playback as well as network streams.
        if (signal == Signal.PLAYING) {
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
                override fun onConnectionFailed(inputId: String) { signal = Signal.UNAVAILABLE }
                override fun onDisconnected(inputId: String) { signal = Signal.UNAVAILABLE }
                override fun onVideoAvailable(inputId: String) {
                    if (signal != Signal.BLOCKED) signal = Signal.PLAYING
                }
                override fun onVideoUnavailable(inputId: String, reason: Int) {
                    if (signal != Signal.BLOCKED) signal = when (reason) {
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING,
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING -> Signal.WAITING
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
                    tuned = false
                    signal = Signal.UNAVAILABLE
                } else if (!tuned) {
                    signal = Signal.WAITING
                    view.setStreamVolume(if (audible) 1f else 0f)
                    view.tune(station.input, station.uri)
                    tuned = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                view.reset()
                tuned = false
                signal = Signal.UNAVAILABLE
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
                    Signal.UNAVAILABLE, Signal.BLOCKED -> onChecked(null)
                    Signal.WAITING -> Unit
                }
            }
        }
        LaunchedEffect(signal) {
            if (signal == Signal.WAITING) {
                delay(15_000)
                signal = Signal.UNAVAILABLE
            }
        }
        LaunchedEffect(audible, signal) {
            view.setStreamVolume(if (audible && signal != Signal.BLOCKED && signal != Signal.UNAVAILABLE) 1f else 0f)
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
            when (signal) {
                Signal.WAITING -> CircularProgressIndicator()
                Signal.PLAYING -> Unit
                else -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Text(if (signal == Signal.BLOCKED) stringResource(R.string.channel_locked_title, channel.shownName)
                        else stringResource(R.string.antenna_unavailable), color = Color.White)
                }
            }
        }
    }
}
