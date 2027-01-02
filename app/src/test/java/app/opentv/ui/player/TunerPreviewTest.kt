/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.graphics.Rect
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [30])
class TunerPreviewTest {
    @Test fun onlyKnownInputAndFirmwareUsePanelCoordinates() {
        val input = "com.tcl.tvinput/.TDTVInputService/HW1/2/3/4"
        assertThat(usesPanelCoordinates(input, "mt5867", 30)).isTrue()
        assertThat(usesPanelCoordinates(input, "other", 30)).isFalse()
        assertThat(usesPanelCoordinates(input, "mt5867", 31)).isFalse()
        assertThat(usesPanelCoordinates("usb/.Tuner/1", "mt5867", 30)).isFalse()
    }

    @Test fun aTouchOnThePictureIsLeftToTheApp() {
        val view = tunerView(ApplicationProvider.getApplicationContext(), "usb/.Tuner/1")
        // Whatever would take it: with Android's own view, that is the tuner's app.
        view.setOnTouchListener { _, _ -> true }
        val touch = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5f, 5f, 0)
        assertThat(view.dispatchTouchEvent(touch)).isFalse()
        touch.recycle()
    }

    @Test fun convertsBothEdgesAndKeepsAnEdgeAlignedPreviewInsideThePanel() {
        val preview = Rect(21, 15, 446, 254)
        adjustTunerFrame(preview, 1280, 720, 1920, 1080)
        assertThat(preview).isEqualTo(Rect(32, 23, 669, 381))
        val corner = Rect(854, 480, 1280, 720)
        adjustTunerFrame(corner, 1280, 720, 1920, 1080)
        assertThat(corner).isEqualTo(Rect(1281, 720, 1920, 1080))
    }

    @Test fun leavesFullscreenAndIncompatibleModesAlone() {
        val full = Rect(0, 0, 1280, 720)
        adjustTunerFrame(full, 1280, 720, 1920, 1080)
        assertThat(full).isEqualTo(Rect(0, 0, 1280, 720))
        val preview = Rect(21, 15, 446, 254)
        adjustTunerFrame(preview, 1280, 720, 1280, 720)
        adjustTunerFrame(preview, 1280, 720, 1920, 1200)
        adjustTunerFrame(preview, 0, 0, 1920, 1080)
        assertThat(preview).isEqualTo(Rect(21, 15, 446, 254))
    }
}
