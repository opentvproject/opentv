/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.db.PlayedEpisode
import app.opentv.data.model.Episode
import app.opentv.data.model.Series
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where a viewer carries on with a show. */
internal data class CarryOn(
    val episode: Episode,
    val show: Series?,
    /** How far into the episode they are, from 0 to 1. Null if they haven't begun it. */
    val progress: Float?,
    /** When they last played something of the show. */
    val playedAtMillis: Long,
)

/**
 * Where a profile carries on with each show it has played something of, the one played last first: with the
 * episode it left part-way or, once it has seen that to its end, with the next one. A show without a next
 * one is left out.
 *
 * Only playing an episode puts a show here. A tick says that it has been seen, but Trakt can bring
 * hundreds of those at once, and nobody is watching all of these shows.
 *
 * It goes by shows, so however many episodes of one are played, the others keep their place. That takes a
 * few small queries for each provider, and no more shows are looked into than it takes to find [atMost].
 * No provider is asked: an episode that has just come out counts once the page of the show has been opened.
 *
 * @param offered whether the shows of this provider count.
 */
internal suspend fun carryOn(
    database: OpenTvDatabase,
    profileId: Long,
    atMost: Int = Int.MAX_VALUE,
    offered: (sourceId: Long) -> Boolean = { true },
): List<CarryOn> = withContext(Dispatchers.Default) {
    val played = database.positions().lastOfShows(profileId).filter { offered(it.sourceId) }
    buildList {
        // Which of them have come to their end isn't known beforehand.
        for (some in played.chunked(atMost.coerceAtMost(AT_ONCE))) {
            for ((sourceId, last) in some.groupBy { it.sourceId }) addAll(carryOnIn(sourceId, last, profileId, database))
            if (size >= atMost) break
        }
        sortByDescending { it.playedAtMillis }
    }.take(atMost)
}

/** The same for some shows of one provider: of each, the episode that was played [last]. */
private suspend fun carryOnIn(sourceId: Long, last: List<PlayedEpisode>, profileId: Long, database: OpenTvDatabase): List<CarryOn> {
    class Place(val last: PlayedEpisode, val episodeId: Long, val progress: Float?)

    val (ended, begun) = last.partition { it.position.isFinished }
    val places = begun.mapTo(mutableListOf()) { Place(it, it.episodeId, it.position.fraction) }
    if (ended.isNotEmpty()) {
        val ids = ended.map { it.seriesId }
        val stored = database.episodes().numbers(sourceId, ids).sortedBy { it.id }.groupBy { it.seriesId }
        val watched = database.positions().ofShows(profileId, sourceId, ids).associateBy { it.mediaKey }
        ended.mapNotNullTo(places) { played ->
            val all = stored[played.seriesId].orEmpty()
            val itself = all.find { it.id == played.episodeId } ?: return@mapNotNullTo null
            val next = nextAfter(itself, all, watched, { "ep:${it.id}" }, { it.season }, { it.episodeNumber }) ?: return@mapNotNullTo null
            Place(played, next.episode.id, if (next.begun) watched.getValue("ep:${next.episode.id}").fraction else null)
        }
    }
    if (places.isEmpty()) return emptyList()

    val episodes = database.episodes().byIds(places.map { it.episodeId }).associateBy { it.id }
    val shows = database.series().bySeriesIds(sourceId, places.map { it.last.seriesId }).associateBy { it.seriesId }
    return places.mapNotNull { place ->
        episodes[place.episodeId]?.let { CarryOn(it, shows[place.last.seriesId], place.progress, place.last.position.updatedAtMillis) }
    }
}

/** SQLite takes no more than 999 values in one question. */
private const val AT_ONCE = 500
