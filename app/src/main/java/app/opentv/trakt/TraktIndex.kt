/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import app.opentv.core.SearchFold
import app.opentv.data.repo.TitleIdentity
import kotlin.math.abs

/**
 * Finds a provider's film or show among the ones on Trakt's list (films or shows, not both).
 *
 * By TMDB number, else by IMDb number, else by name and year together. A wrong answer would tick
 * something nobody has watched, so where there is any doubt the answer is no.
 */
internal class TraktIndex(titles: List<WatchedTitle>) {
    private val byTmdb = HashMap<Long, WatchedTitle>()
    private val byImdb = HashMap<String, WatchedTitle>()
    private val byName = HashMap<String, MutableList<WatchedTitle>>()
    private val years = HashSet<Int>()

    init {
        for (title in titles) {
            title.media.ids.tmdb?.let { byTmdb[it] = title }
            title.media.ids.imdb?.let { byImdb[it] = title }
            title.media.year?.let { years += it }
            val name = SearchFold.plain(title.media.title.orEmpty())
            if (name.isNotEmpty()) byName.getOrPut(name) { ArrayList(1) } += title
        }
    }

    fun find(title: TitleIdentity): WatchedTitle? = byNumber(title.numbers()) ?: byNameAndYear(title)

    /**
     * The same for a row of the catalogue. There may be 35,000 of them, and tidying up a
     * provider's name is the slow part, so that is only done when nothing else has settled it.
     */
    fun find(isMovie: Boolean, name: String, year: Int?, imdbId: String?, tmdbId: String?): WatchedTitle? {
        val numbers = TraktIds(imdb = TitleIdentity.imdb(imdbId), tmdb = TitleIdentity.tmdb(tmdbId)?.toLongOrNull())
        byNumber(numbers)?.let { return it }
        if (byName.isEmpty() || (year != null && year !in years)) return null
        return byNameAndYear(TitleIdentity.of(isMovie, name, year, imdbId, tmdbId))
    }

    /**
     * What [title] might be when [find] won't say: the same name with a year next to it, as happens
     * when a film opened at a festival, or with no year at all.
     */
    fun near(title: TitleIdentity): List<WatchedTitle> = sameName(title).filter {
        val there = it.media.year
        title.year == null || there == null || abs(title.year - there) <= 1
    }

    private fun byNumber(numbers: TraktIds): WatchedTitle? =
        (byTmdb[numbers.tmdb] ?: byImdb[numbers.imdb])?.takeIf { it.media.ids.agreesWith(numbers) }

    private fun byNameAndYear(title: TitleIdentity): WatchedTitle? =
        if (title.year == null) null else sameName(title).filter { it.media.year == title.year }.singleOrNull()

    /** Leaves out the ones whose own number says they are something else. */
    private fun sameName(title: TitleIdentity): List<WatchedTitle> {
        val named = byName[SearchFold.plain(title.title)] ?: return emptyList()
        return named.filter { it.media.ids.agreesWith(title.numbers()) }
    }
}
