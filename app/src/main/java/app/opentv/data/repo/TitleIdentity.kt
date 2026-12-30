/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.ReusedRegex
import app.opentv.data.parser.VodTitleCleaner

/**
 * What a film or episode is called outside its provider, for services that know titles by name, year
 * and public number: intro times, subtitle search, Trakt.
 *
 * For an episode, [title], [year] and the ids are the show's.
 */
data class TitleIdentity(
    val isMovie: Boolean,
    val title: String,
    val year: Int?,
    val imdbId: String? = null,
    val tmdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
) {
    companion object {
        private val YEAR = ReusedRegex("""[(\[]((?:19|20)\d{2})[)\]]\s*$""")
        private val IMDB = ReusedRegex("""tt\d{5,}""")

        /** From what a provider says of a film, or of an episode's show, in its own untidy [name]. */
        fun of(
            isMovie: Boolean,
            name: String,
            year: Int?,
            imdbId: String?,
            tmdbId: String?,
            season: Int? = null,
            episode: Int? = null,
        ): TitleIdentity {
            val tidy = VodTitleCleaner.clean(name)
            return TitleIdentity(isMovie, withoutYear(tidy), year ?: yearIn(tidy), imdb(imdbId), tmdb(tmdbId), season, episode)
        }

        /** A year written at the end of a name, "Dune (2021)", when the provider sent none of its own. */
        fun yearIn(name: String): Int? = YEAR.find(name.trim())?.groupValues?.get(1)?.toIntOrNull()

        fun withoutYear(name: String): String = YEAR.replace(name.trim(), "").trim().ifEmpty { name.trim() }

        /** `tt0944947`, or null for the empty strings and zeros panels put in the same field. */
        fun imdb(raw: String?): String? = raw?.trim()?.takeIf { IMDB.matches(it) }

        fun tmdb(raw: String?): String? = raw?.trim()?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true }
    }
}
