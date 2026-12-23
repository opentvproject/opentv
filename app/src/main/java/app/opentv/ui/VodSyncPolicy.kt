/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import app.opentv.data.model.Source

/** Which providers to ask for their films and shows when Movies or Shows opens. */
internal object VodSyncPolicy {
    /** How long a fetched catalogue is trusted before opening the app again fetches it anew. */
    const val TTL_MILLIS = 12L * 60 * 60 * 1000

    /**
     * The same for a media server. It answers in a moment, people look for what they have just added
     * to it, and what they watched there on another device should show here.
     */
    const val SERVER_TTL_MILLIS = 15L * 60 * 1000

    /** [askedAt]: when a source was last asked in this run of the app. [syncedAt]: when it last answered, or 0. */
    fun due(sources: List<Source>, askedAt: Map<Long, Long>, syncedAt: (Long) -> Long, now: Long): List<Source> =
        sources.filter { source ->
            val asked = askedAt[source.id]
            val last = syncedAt(source.id)
            if (source.kind.isMediaServer) {
                now - maxOf(asked ?: 0L, last) !in 0 until SERVER_TTL_MILLIS
            } else {
                asked == null && !(last > 0 && now - last < TTL_MILLIS)
            }
        }
}
