/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.media.tv.TvView
import android.os.Build
import android.view.MotionEvent
import androidx.core.view.DisplayCompat
import kotlin.math.roundToInt

internal fun tunerView(context: Context, service: String): TvView =
    if (usesPanelCoordinates(service, Build.HARDWARE, Build.VERSION.SDK_INT)) PanelTunerView(context) else TunerView(context)

/** Leaves every touch to the app. Android would hand them to the tuner, and a tap on the picture did nothing. */
private open class TunerView(context: Context) : TvView(context) {
    override fun dispatchTouchEvent(event: MotionEvent) = false
}

// This TCL input interprets the TvView session frame in panel pixels. Android
// still lays out and clips the SurfaceView in the lower-resolution UI space.
private class PanelTunerView(context: Context) : TunerView(context) {
    private val panel by lazy { DisplayCompat.getMode(context, display) }

    override fun getGlobalVisibleRect(rect: Rect, globalOffset: Point?): Boolean {
        if (!super.getGlobalVisibleRect(rect, globalOffset)) return false
        if (globalOffset == null && isAttachedToWindow) {
            val mode = display.mode
            if (rootView.width == mode.physicalWidth && rootView.height == mode.physicalHeight) {
                adjustTunerFrame(rect, mode.physicalWidth, mode.physicalHeight,
                    panel.physicalWidth, panel.physicalHeight)
            }
        }
        return true
    }
}

internal fun usesPanelCoordinates(service: String, hardware: String, sdk: Int) =
    hardware == "mt5867" && sdk == 30 && service.startsWith("com.tcl.tvinput/.TDTVInputService/")

internal fun adjustTunerFrame(rect: Rect, width: Int, height: Int, panelWidth: Int, panelHeight: Int) {
    if (width <= 0 || height <= 0 || panelWidth <= width || panelHeight <= height ||
        panelWidth.toLong() * height != panelHeight.toLong() * width ||
        rect.isEmpty || rect.left < 0 || rect.top < 0 || rect.right > width || rect.bottom > height ||
        rect.width() == width || rect.height() == height) return
    val scale = panelWidth.toDouble() / width
    rect.set((rect.left * scale).roundToInt(), (rect.top * scale).roundToInt(),
        (rect.right * scale).roundToInt(), (rect.bottom * scale).roundToInt())
}
