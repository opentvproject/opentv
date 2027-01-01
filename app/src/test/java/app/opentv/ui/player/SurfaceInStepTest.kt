/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import androidx.media3.common.util.UnstableApi
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A video surface gets its new size with the next frame, so there has to be one. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SurfaceInStepTest {
    private fun asksForAFrame(surface: View, width: Int, height: Int): Boolean {
        surface.layout(0, 0, width, height)
        // What the layout itself asks for belongs to the frame that is being drawn already.
        shadowOf(surface).clearWasInvalidated()
        shadowOf(Looper.getMainLooper()).idle()
        return shadowOf(surface).wasInvalidated()
    }

    @Test
    fun `every new size of the picture asks for one more frame`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = liveVideoView(activity)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val surface = checkNotNull(view.videoSurfaceView)
        assertThat(asksForAFrame(surface, 640, 360)).isTrue()
        assertThat(asksForAFrame(surface, 640, 360)).isFalse()
        assertThat(asksForAFrame(surface, 1920, 1080)).isTrue()
        assertThat(asksForAFrame(surface, 1440, 1080)).isTrue()
    }
}
