/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo.server

import app.opentv.data.remote.server.ServerEvent
import app.opentv.player.WatchEvent
import app.opentv.player.WatchListener

/**
 * Tells a media server what is being watched from it, so its own apps, and OpenTV on the user's
 * other devices, carry on from there. What can't be delivered now is noted and goes with the next
 * refresh: see [ServerLibrary].
 */
class ServerWatchListener(
    private val servers: MediaServers,
    private val library: ServerLibrary,
    private val notes: ServerNotes,
) : WatchListener {

    override suspend fun onWatch(event: WatchEvent) {
        val title = servers.title(event.mediaKey) ?: return
        if (event.profileId != library.profileOf(title.source)) return
        // Whether it stopped or was marked, this is the last word on it for now.
        val settles = event.kind in SETTLES
        // Noted first. The app can be closed, or the network gone, before the server has answered.
        if (settles) notes.change(title.source.id) { it.copy(untold = it.untold + event.mediaKey) }
        servers.ask(title.source) { server ->
            fun event(kind: WatchEvent.Kind) = when (kind) {
                WatchEvent.Kind.START -> ServerEvent.START
                WatchEvent.Kind.PAUSE -> ServerEvent.PAUSE
                WatchEvent.Kind.STOP -> ServerEvent.STOP
                else -> ServerEvent.PROGRESS
            }
            when (event.kind) {
                WatchEvent.Kind.MARKED_WATCHED -> setWatched(server, title.itemId, true)
                WatchEvent.Kind.MARKED_UNWATCHED -> setWatched(server, title.itemId, false)
                else -> report(server, title.itemId, event.sessionId, event(event.kind), event.positionMillis, event.durationMillis)
            }
        }
        if (settles) notes.change(title.source.id) { it.copy(untold = it.untold - event.mediaKey) }
    }

    private companion object {
        val SETTLES = setOf(WatchEvent.Kind.STOP, WatchEvent.Kind.MARKED_WATCHED, WatchEvent.Kind.MARKED_UNWATCHED)
    }
}
