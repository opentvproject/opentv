/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.util.Log
import app.opentv.core.AppSettings
import app.opentv.data.db.SkipMarkerDao
import app.opentv.data.model.SkipKind
import app.opentv.data.model.SkipMarker
import app.opentv.data.remote.IntroDbClient
import app.opentv.player.skip.SkipOrigins
import app.opentv.player.skip.SkipScopes
import app.opentv.player.skip.SkipSegment
import app.opentv.player.skip.toSegment
import java.io.IOException

/** Intro, recap and end-credit times: the viewer's own, and those found online. */
class SkipRepository(
    private val dao: SkipMarkerDao,
    private val catalog: CatalogRepository,
    private val introDb: IntroDbClient,
    private val settings: AppSettings,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** What the viewer marked for the season [mediaKey] belongs to. Nothing for a film. */
    suspend fun marked(mediaKey: String): List<SkipSegment> {
        val scope = seasonScope(mediaKey) ?: return emptyList()
        return dao.forScopes(listOf(scope)).map { it.toSegment() }
    }

    /**
     * Times from the online database, when the viewer has switched that on. An answer is kept for
     * good; finding nothing is kept for a week, since new episodes are often added within days.
     */
    suspend fun online(mediaKey: String): List<SkipSegment> {
        if (!settings.skipLookup.value) return emptyList()
        val scope = SkipScopes.title(mediaKey)
        val known = dao.forScopes(listOf(scope))
        val found = known.filter { it.origin == SkipOrigins.INTRO_DB }
        if (found.isNotEmpty()) return found.map { it.toSegment() }
        val now = clock()
        if (known.any { it.origin == SkipOrigins.NOTHING && now - it.updatedAtMillis < ASK_AGAIN_MILLIS }) return emptyList()

        val title = catalog.identify(mediaKey) ?: return emptyList()
        // Without its public number the show can't be asked about. That needs a media server's
        // details or the viewer's TMDB key, either of which may turn up later, so it isn't noted.
        val imdbId = catalog.imdbIdFor(mediaKey, title) ?: return emptyList()
        val segments = try {
            introDb.segments(imdbId, title.season, title.episode)
        } catch (e: IOException) {
            Log.i(TAG, "Intro times could not be looked up: ${e.message}")
            return emptyList()
        }
        dao.upsertAll(
            if (segments.isEmpty()) {
                listOf(SkipMarker(scope, SkipKind.INTRO, 0, 0, SkipOrigins.NOTHING, now))
            } else {
                segments.map { SkipMarker(scope, it.kind, it.startMillis, it.endMillis, SkipOrigins.INTRO_DB, now) }
            },
        )
        // The viewer may have switched the lookup off while it was being asked.
        if (!settings.skipLookup.value) dao.deleteAllBut(SkipOrigins.VIEWER)
        return segments
    }

    /** Marks a stretch for the whole season. False when [mediaKey] isn't an episode. */
    suspend fun mark(mediaKey: String, kind: SkipKind, startMillis: Long, endMillis: Long): Boolean {
        val scope = seasonScope(mediaKey) ?: return false
        dao.upsertAll(listOf(SkipMarker(scope, kind, startMillis, endMillis, SkipOrigins.VIEWER, clock())))
        return true
    }

    suspend fun forgetMarked(mediaKey: String) {
        val scope = seasonScope(mediaKey) ?: return
        SkipKind.entries.forEach { dao.delete(scope, it) }
    }

    /** Switches the online lookup on or off. Off also forgets everything it brought in. */
    suspend fun setLookup(enabled: Boolean) {
        settings.setSkipLookup(enabled)
        if (!enabled) dao.deleteAllBut(SkipOrigins.VIEWER)
    }

    private suspend fun seasonScope(mediaKey: String): String? {
        if (Addons.isKey(mediaKey)) {
            val title = catalog.identify(mediaKey) ?: return null
            // No provider has the number 0.
            return title.season?.let { SkipScopes.season(0, title.imdbId ?: title.title, it) }
        }
        if (!mediaKey.startsWith("ep:")) return null
        val episode = mediaKey.removePrefix("ep:").toLongOrNull()?.let { catalog.episode(it) } ?: return null
        return SkipScopes.season(episode.sourceId, episode.seriesId, episode.season)
    }

    private companion object {
        const val TAG = "SkipRepository"
        const val ASK_AGAIN_MILLIS = 7L * 24 * 60 * 60 * 1000
    }
}
