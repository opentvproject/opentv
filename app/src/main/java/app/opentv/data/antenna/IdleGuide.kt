/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.antenna

import android.media.tv.TvContentRating
import android.media.tv.TvInputManager
import android.media.tv.TvView
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.opentv.core.ServiceLocator
import app.opentv.data.work.QuietTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Group only known DVB transports. Unknown transport IDs never imply the same multiplex. */
internal fun TerrestrialChannel.transportKey() =
    if (transport > 0) "$input/$network/$transport" else key

/** Activity-owned. Never wake the box or hold the tuner after leaving an idle menu. */
internal class IdleGuide(private val activity: ComponentActivity) {
    private var menu = false
    private var viewers = 0
    private var timer: Job? = null
    private var tuner: TvView? = null
    private var nextPass = 0L
    private val attempted = mutableMapOf<String, Long>()

    fun menu(visible: Boolean) {
        menu = visible
        restart()
    }

    fun viewer(enter: Boolean) {
        viewers += if (enter) 1 else -1
        restart()
    }

    fun stop() {
        timer?.cancel()
        timer = null
        release()
    }

    private fun release() {
        val view = tuner ?: return
        tuner = null
        view.setCallback(null)
        view.reset()
        (view.parent as? ViewGroup)?.removeView(view)
        Log.d("IdleGuide", "Released idle tuner")
    }

    private fun permitted(): Boolean =
        menu && viewers == 0 && activity.hasWindowFocus() &&
            activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
            ServiceLocator.get(activity).settings.idleAntennaGuide.value &&
            Antenna.allowed(activity) &&
            activity.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            activity.getSystemService(TvInputManager::class.java)?.isParentalControlsEnabled == false

    fun restart() {
        stop()
        if (!menu || viewers != 0) return
        timer = activity.lifecycleScope.launch {
            while (true) {
                delay(maxOf(60_000L, nextPass - SystemClock.elapsedRealtime()))
                if (!permitted()) return@launch
                try {
                    refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    Log.w("IdleGuide", "Reception unavailable: ${e.javaClass.simpleName}")
                } finally {
                    release()
                }
                nextPass = SystemClock.elapsedRealtime() + 15 * 60_000L
            }
        }
    }

    private suspend fun refresh() {
        val graph = ServiceLocator.get(activity)
        if (QuietTime.isBusy(graph)) return
        val db = graph.database
        val rows = Antenna.refresh(activity, db) ?: return
        if (rows.isEmpty()) return
        val start = System.currentTimeMillis()
        val before = withContext(Dispatchers.IO) { Antenna.coverage(activity, rows, start) }
        val groups = rows.groupBy { it.transportKey() }
        attempted.keys.retainAll(groups.keys)
        val order = groups.keys.sortedWith(compareBy<String> { attempted[it] ?: 0L }
            .thenBy { key -> groups.getValue(key).minOf { before[it.id] ?: 0L } })
        var visits = 0
        for (key in order) {
            if (!permitted() || visits >= 5) break
            val group = groups.getValue(key)
            // A previous tune can replenish several services, including on boxes without TSIDs.
            val current = withContext(Dispatchers.IO) { Antenna.coverage(activity, group, start) }
            val station = group.firstOrNull {
                val end = current[it.id] ?: 0L
                end < start + 3 * 3_600_000L && end <= (before[it.id] ?: 0L)
            } ?: continue
            val verified = Antenna.resolve(activity, station.channel(0)) ?: continue
            if (!permitted()) break
            attempted[key] = SystemClock.elapsedRealtime()
            visits++
            try {
                tune(verified)
                delay(10_000)
            } finally {
                release()
            }
            if (!permitted()) break
            val after = withContext(Dispatchers.IO) { Antenna.coverage(activity, rows, start) }
            Log.d("IdleGuide", "Pass visit $visits, services extended: ${rows.count { (after[it.id] ?: 0L) > (before[it.id] ?: 0L) }}")
            Antenna.refresh(activity, db)
        }
    }

    private fun tune(station: TerrestrialChannel) {
        val parent = activity.findViewById<FrameLayout>(android.R.id.content)
        val view = TvView(activity)
        tuner = view
        view.isFocusable = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        view.setCallback(object : TvView.TvInputCallback() {
            override fun onContentBlocked(inputId: String, rating: TvContentRating) = stop()
            override fun onConnectionFailed(inputId: String) = stop()
            override fun onDisconnected(inputId: String) = stop()
            override fun onVideoAvailable(inputId: String) { view.setStreamVolume(0f) }
        })
        // Some TV inputs publish listings only with an attached surface. Keep it behind the UI.
        parent.addView(view, 0, FrameLayout.LayoutParams(1, 1))
        view.setStreamVolume(0f)
        view.tune(station.input, station.uri)
        Log.d("IdleGuide", "Muted idle tune")
    }
}
