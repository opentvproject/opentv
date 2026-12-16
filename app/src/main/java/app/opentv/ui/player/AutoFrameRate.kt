/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.os.Build
import android.view.Display
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.opentv.core.ServiceLocator
import app.opentv.core.findActivity
import app.opentv.isRunningOnTelevision
import app.opentv.player.FrameRateMatcher

/**
 * Matches the television's refresh rate to what is playing, while [player] is on screen.
 *
 * Done with the window's preferred display mode, which Android TV has honoured since Android 6 and
 * which is the only way to ask for a switch that isn't seamless (most TVs blank for a moment when
 * they change rate). On Android 11 and later Media3 already tells the surface the content's frame
 * rate for the seamless cases; this covers the rest. Off unless the viewer turned it on, TV only,
 * and the mode the screen had is put back when the player leaves.
 */
@OptIn(UnstableApi::class)
@Composable
fun AutoFrameRate(player: ExoPlayer) {
    val context = LocalContext.current
    val settings = remember { ServiceLocator.get(context).settings }
    val enabled by settings.autoFrameRate.collectAsState()
    val television = remember { isRunningOnTelevision(context) }
    if (!enabled || !television || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return

    DisposableEffect(player) {
        val window = context.findActivity()?.window
        val original = window?.attributes?.preferredDisplayModeId ?: 0

        fun apply(format: Format?) {
            val w = window ?: return
            @Suppress("DEPRECATION")
            val display: Display = w.decorView.display ?: w.windowManager.defaultDisplay ?: return
            val current = display.mode
            val modes = display.supportedModes.map { it.toMatcherMode() }
            val target = FrameRateMatcher.pick(modes, current.toMatcherMode(), format?.frameRate ?: Format.NO_VALUE.toFloat())
                ?: return
            if (w.attributes.preferredDisplayModeId == target.id) return
            w.attributes = w.attributes.apply { preferredDisplayModeId = target.id }
        }

        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val video = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected } ?: return
                val index = (0 until video.length).firstOrNull { video.isTrackSelected(it) } ?: return
                apply(video.getTrackFormat(index))
            }
        }
        player.addListener(listener)
        player.videoFormat?.let(::apply)
        onDispose {
            player.removeListener(listener)
            window?.let { w ->
                if (w.attributes.preferredDisplayModeId != original) {
                    w.attributes = w.attributes.apply { preferredDisplayModeId = original }
                }
            }
        }
    }
}

private fun Display.Mode.toMatcherMode() =
    FrameRateMatcher.Mode(modeId, physicalWidth, physicalHeight, refreshRate)
