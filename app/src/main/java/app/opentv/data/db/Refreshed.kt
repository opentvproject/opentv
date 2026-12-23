/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.db

import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series

/** A row's own id beside the one its provider knows it by. */
data class StoredId(val id: Long, val itemId: String)

/** The rows whose title isn't in [listed] any more. */
internal fun List<StoredId>.notAmong(listed: Collection<String>): List<Long> {
    val still = listed.toHashSet()
    return filter { it.itemId !in still }.map { it.id }
}

/*
 * What a refresh makes of a title that is stored already. The provider's word goes, but a list says
 * less than a title's own page does, so what it leaves out is kept from before.
 */

internal fun Movie.replacing(stored: Movie): Movie = copy(
    id = stored.id,
    favourite = stored.favourite,
    posterUrl = posterUrl ?: stored.posterUrl,
    rating = rating ?: stored.rating,
    year = year ?: stored.year,
    plot = plot ?: stored.plot,
    durationSeconds = durationSeconds ?: stored.durationSeconds,
    addedMillis = addedMillis.takeIf { it > 0 } ?: stored.addedMillis,
    backdropUrl = backdropUrl ?: stored.backdropUrl,
    cast = cast ?: stored.cast,
    genre = genre ?: stored.genre,
    tmdbId = tmdbId ?: stored.tmdbId,
    director = director ?: stored.director,
    imdbId = imdbId ?: stored.imdbId,
)

internal fun Series.replacing(stored: Series): Series = copy(
    id = stored.id,
    favourite = stored.favourite,
    posterUrl = posterUrl ?: stored.posterUrl,
    rating = rating ?: stored.rating,
    year = year ?: stored.year,
    plot = plot ?: stored.plot,
    addedMillis = addedMillis.takeIf { it > 0 } ?: stored.addedMillis,
    backdropUrl = backdropUrl ?: stored.backdropUrl,
    cast = cast ?: stored.cast,
    genre = genre ?: stored.genre,
    tmdbId = tmdbId ?: stored.tmdbId,
    imdbId = imdbId ?: stored.imdbId,
)

internal fun Episode.replacing(stored: Episode): Episode = copy(
    id = stored.id,
    plot = plot ?: stored.plot,
    durationSeconds = durationSeconds ?: stored.durationSeconds,
    stillUrl = stillUrl ?: stored.stillUrl,
)
