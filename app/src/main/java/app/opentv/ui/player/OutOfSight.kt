/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.opentv.core.PipState
import app.opentv.core.findActivity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest

/**
 * Says when nobody can see the channel any more, and when somebody can again (issue #305).
 *
 * On a television that is as soon as the app has left the screen: after Home, with another app in front, in
 * standby. A phone goes on, as it may be in a pocket to be listened to. There it is so once the small window has
 * been closed: nothing is left then that it could be turned off with.
 *
 * This goes by the activity. The page's own lifecycle also stops when it makes way for the guide, which goes on
 * with the same stream.
 *
 * @param onTelevision this is a television, or is used as one.
 */
@Composable
internal fun WhenOutOfSight(onTelevision: Boolean, gone: () -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val app = context.findActivity() as? LifecycleOwner ?: LocalLifecycleOwner.current
    val isTelevision by rememberUpdatedState(onTelevision)
    val whenGone by rememberUpdatedState(gone)
    val whenBack by rememberUpdatedState(back)
    DisposableEffect(app) {
        // The page can be put up while nobody is there, too: by a reminder's countdown, or one that starts with the app.
        var isGone = isTelevision && !app.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (isGone) whenGone()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> if (isTelevision || hasClosedSmallWindow(context)) {
                    isGone = true
                    whenGone()
                }
                Lifecycle.Event.ON_START -> if (isGone) {
                    isGone = false
                    whenBack()
                }
                else -> Unit
            }
        }
        app.lifecycle.addObserver(observer)
        onDispose { app.lifecycle.removeObserver(observer) }
    }
}

/**
 * Waits until somebody can see the page that calls for this. One that has made way for another page waits for ever.
 *
 * The app goes on changing pages while it is away, for a recording that begins or a reminder's channel. Only the fade
 * from one to the other stands still until somebody is there, and for its length both of them are.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberPageSeen(): suspend () -> Unit {
    // The same page gets another owner when it is put up once more with something else to play.
    val owner by rememberUpdatedState(LocalLifecycleOwner.current)
    return remember {
        {
            snapshotFlow { owner }.flatMapLatest { it.lifecycle.currentStateFlow }.first { it.isAtLeast(Lifecycle.State.STARTED) }
            Unit
        }
    }
}

/** A small window that has left the screen has been closed, unless it is the screen that is off. */
private fun hasClosedSmallWindow(context: Context): Boolean =
    PipState.inPip.value && context.getSystemService(PowerManager::class.java)?.isInteractive != false
