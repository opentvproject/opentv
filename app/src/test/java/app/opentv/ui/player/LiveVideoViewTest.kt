/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.app.Application
import android.view.SurfaceView
import android.view.View
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LiveVideoViewTest {
    @Test
    fun `live video keeps the picture, shutter and captions without building a second set of controls`() {
        val view = liveVideoView(ApplicationProvider.getApplicationContext())
        assertThat(view.videoSurfaceView).isInstanceOf(SurfaceView::class.java)
        assertThat(view.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)).isNotNull()
        assertThat(view.subtitleView).isNotNull()
        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        assertThat(view.resizeMode).isEqualTo(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
        assertThat(view.useController).isFalse()
        assertThat(view.findViewById<View>(androidx.media3.ui.R.id.exo_controller)).isNull()
    }
}
