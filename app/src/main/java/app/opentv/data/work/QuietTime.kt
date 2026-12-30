/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.work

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
    /**
     * Whether an update had better wait now: something plays, or starts within [QUIET_MILLIS]. One that is due
     * when the app opens would otherwise get in just before the channel, and run alongside it. (#236)
     */
    suspend fun isBusy(graph: ServiceLocator.Graph): Boolean =
        graph.settings.liteMode.value && guideLasts(graph) &&
            withTimeoutOrNull(QUIET_MILLIS) { StreamsInUse.urls.first { it.isNotEmpty() } } != null

    /** Returns at once unless in Lite mode. There, when nothing has played for a little while. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun await(graph: ServiceLocator.Graph) {
        if (!graph.settings.liteMode.value || !guideLasts(graph)) return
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
