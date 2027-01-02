/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.opentv.R

/** All that shows live video has its own Compose controls around it. */
@UnstableApi
internal fun liveVideoView(context: Context): PlayerView =
    (LayoutInflater.from(context).inflate(R.layout.live_video_view, null) as PlayerView).apply {
        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    }.keepSurfaceInStep()

/**
 * Keeps the picture as large as its place on the screen.
 *
 * Compose gives a view its new size while it draws, and Android gives a video surface that size with the frame after
 * that one. Once a picture is enlarged or stretched, nothing else changes on the screen, so there may be no such frame:
 * the picture would stay small, in the corner. So every new size asks for one more frame.
 */
@UnstableApi
internal fun PlayerView.keepSurfaceInStep(): PlayerView = apply {
    videoSurfaceView?.addOnLayoutChangeListener { surface, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) surface.post(surface::invalidate)
    }
}
