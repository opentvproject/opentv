/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.work

import android.os.SystemClock
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.player.StreamsInUse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull

/**
 * In Lite mode, whatever the app updates by itself waits while something is played, recorded or cast.
 * Reading a large guide takes a small device as much as the picture does, and it is the picture that
 * stutters. It doesn't wait for ever, for where the television is always on the guide would run out,
 * and not at all once it has.
 */
internal object QuietTime {
    val input = RecentInput()

    /**
     * Whether an update had better wait now: something plays, or starts within [QUIET_MILLIS]. One that is due
     * when the app opens would otherwise get in just before the channel, and run alongside it. (#236)
     */
    suspend fun isBusy(graph: ServiceLocator.Graph): Boolean =
        graph.settings.liteMode.value && guideLasts(graph) &&
            withTimeoutOrNull(QUIET_MILLIS) { StreamsInUse.urls.first { it.isNotEmpty() } } != null

    /** Give active navigation a short head start. In Lite mode wait for playback itself to stop. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun await(graph: ServiceLocator.Graph, recent: RecentInput = input) {
        val settings = graph.settings
        if (!settings.liteMode.value) {
            // At launch the guide preview may not have opened its stream yet. Full-screen resume
            // already has a head start in OpenTvApp.
            val preview = settings.appMode.value == AppSettings.AppMode.TV && settings.guideVideo.value &&
                settings.lastChannelId > 0 && !settings.resumeLastChannel.value
            return recent.await(graph, openingPreview = preview)
        }
        if (!guideLasts(graph)) return
        withTimeoutOrNull(LONGEST_WAIT_MILLIS) {
            combine(graph.settings.liteMode, StreamsInUse.urls) { lite, urls -> lite && urls.isNotEmpty() }
                .distinctUntilChanged()
                .transformLatest { busy ->
                    // From one channel to the next, nothing plays for a moment either.
                    if (!busy) {
                        delay(QUIET_MILLIS)
                        emit(Unit)
                    }
                }
                .first()
        }
    }

    /** Whether the guide has enough in it for the wait. If the viewer has none switched on, there is none to run out. */
    private suspend fun guideLasts(graph: ServiceLocator.Graph): Boolean =
        graph.database.epgFeeds().enabled().isEmpty() ||
            graph.database.programmes().reachesBeyond(System.currentTimeMillis() + LONGEST_WAIT_MILLIS)

    const val QUIET_MILLIS = 20_000L
    const val LONGEST_WAIT_MILLIS = 4 * 60 * 60_000L
}

/** Remember only a deadline, never the key or touch. No per-event jobs or database work. */
internal class RecentInput(private val now: () -> Long = SystemClock::elapsedRealtime) {
    @Volatile private var quietAt = 0L

    fun record() {
        quietAt = now() + QuietTime.QUIET_MILLIS
    }

    /** A cached guide can wait briefly while the viewer moves around over a playing stream. */
    suspend fun await(graph: ServiceLocator.Graph, openingPreview: Boolean = false) {
        if (!graph.settings.liveEnabled.value) return
        if (!openingPreview && (quietAt <= now() || StreamsInUse.urls.value.isEmpty())) return
        val feeds = graph.database.epgFeeds().enabled()
        if (feeds.isEmpty() || feeds.any { it.lastSyncMillis == 0L && !it.lastFailed }) return
        if (!graph.database.programmes().enabledGuideLastsUntil(System.currentTimeMillis() + QuietTime.LONGEST_WAIT_MILLIS)) return

        awaitPause(openingPreview)
    }

    /** Keep the same job and retry count. Even continuous input cannot postpone it indefinitely. */
    suspend fun awaitPause(openingPreview: Boolean = false) {
        withTimeoutOrNull(MAX_WAIT_MILLIS) {
            if (openingPreview) delay(QuietTime.QUIET_MILLIS)
            while (StreamsInUse.urls.value.isNotEmpty()) {
                val remaining = quietAt - now()
                if (remaining <= 0) break
                delay(remaining)
            }
        }
    }

    companion object {
        const val MAX_WAIT_MILLIS = 90_000L
    }
}
