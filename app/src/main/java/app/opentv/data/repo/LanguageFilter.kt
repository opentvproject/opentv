/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.db.LanguageRow
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.StreamKind
import app.opentv.data.parser.LanguageDetector

/**
 * The languages the viewer has hidden, worked out against the categories of one kind: of channels, films or
 * shows. While nothing is hidden there is none of these, and no list is looked through.
 *
 * Favourites are asked about like all others. A list that a favourite belongs in regardless says so itself.
 */
data class HiddenLanguages(
    private val hidden: Set<String>,
    /** What the names of the categories say, by [AppSettings.categoryKey]. */
    private val ofCategories: Map<String, String>,
    /** A channel's name is read a little differently from a title; see [LanguageDetector.detect]. */
    private val areChannels: Boolean,
) {
    fun hides(sourceId: Long, categoryId: String?, name: String): Boolean {
        // No category names a language: no need for a "source|category" key for every one.
        val inCategory = if (ofCategories.isEmpty()) null else ofCategories[AppSettings.categoryKey(sourceId, categoryId)]
        return LanguageDetector.isHidden(LanguageDetector.detect(name, inCategory, areChannels), hidden)
    }

    fun hides(channel: Channel): Boolean = hides(channel.sourceId, channel.categoryId, channel.name)

    fun hides(movie: Movie): Boolean = hides(movie.sourceId, movie.categoryId, movie.name)

    fun hides(series: Series): Boolean = hides(series.sourceId, series.categoryId, series.name)

    fun hides(row: LanguageRow): Boolean = hides(row.sourceId, row.categoryId, row.name)
}

/**
 * Applies the user's hidden languages to a list of channels, movies or shows.
 *
 * Query-time on purpose: nothing is written to the items, so switching a language back on is instant and a
 * re-sync cannot undo or duplicate the choice. Items whose language cannot be determined are always kept
 * (see [LanguageDetector]).
 *
 * Pure so it can be tested without a database.
 */
object LanguageFilter {

    /** `sourceId|categoryId` → the language that category's name announces. Computed once per category list. */
    fun categoryLanguages(categories: List<Category>): Map<String, String> {
        val out = HashMap<String, String>()
        for (c in categories) {
            LanguageDetector.ofCategory(c.name)?.let { out[AppSettings.categoryKey(c.sourceId, c.id)] = it }
        }
        return out
    }

    /** One row of the picker: how much of each kind is in [language], and a few titles to judge it by. */
    data class Stat(
        val language: String,
        val channels: Int,
        val movies: Int,
        val shows: Int,
        val samples: List<String>,
    ) {
        val total: Int get() = channels + movies + shows
    }

    /**
     * Counts what each detectable language holds, a page of rows at a time so the whole catalogue never has
     * to sit in memory at once (a large library is 100,000+ titles, and a Fire Stick has about 1.8 GB).
     * Undetectable items are not listed: they are never hidden, so there is nothing to choose about them.
     */
    class Census {
        private class Acc { var c = 0; var m = 0; var s = 0; val samples = LinkedHashSet<String>() }
        private val acc = LinkedHashMap<String, Acc>()

        fun add(kind: StreamKind, rows: List<LanguageRow>, categoryLanguages: Map<String, String>) {
            val noCategories = categoryLanguages.isEmpty()
            for (r in rows) {
                val inCategory = if (noCategories) null else categoryLanguages[AppSettings.categoryKey(r.sourceId, r.categoryId)]
                val lang = LanguageDetector.detect(r.name, inCategory, isChannel = kind == StreamKind.LIVE) ?: continue
                val a = acc.getOrPut(lang) { Acc() }
                when (kind) { StreamKind.LIVE -> a.c++; StreamKind.MOVIE -> a.m++; StreamKind.SERIES -> a.s++ }
                if (a.samples.size < SAMPLE_COUNT) a.samples += r.name
            }
        }

        fun result(): List<Stat> =
            acc.map { (l, a) -> Stat(l, a.c, a.m, a.s, a.samples.toList()) }
                .sortedWith(compareByDescending<Stat> { it.total }.thenBy { it.language })
    }

    /** [Census] over lists already in memory: for tests and small inputs. */
    fun census(
        channels: List<LanguageRow>,
        movies: List<LanguageRow>,
        shows: List<LanguageRow>,
        live: Map<String, String>,
        movieCats: Map<String, String>,
        showCats: Map<String, String>,
    ): List<Stat> = Census().apply {
        add(StreamKind.LIVE, channels, live)
        add(StreamKind.MOVIE, movies, movieCats)
        add(StreamKind.SERIES, shows, showCats)
    }.result()

    /**
     * These favourites as they are to be listed. They stay whatever their language, but a channel is one line in the
     * guide, and its star goes to all its copies: of those, the ones in a hidden language go.
     */
    fun favourites(all: List<Channel>, hidden: HiddenLanguages): List<Channel> {
        val inHidden = all.mapNotNullTo(HashSet()) { channel -> channel.id.takeIf { hidden.hides(channel) } }
        val others = all.mapNotNullTo(HashSet()) { channel -> channel.groupKey.takeIf { it.isNotEmpty() && channel.id !in inHidden } }
        return all.filter { it.id !in inHidden || it.groupKey !in others }
    }

    const val SAMPLE_COUNT = 3

    /** The categories with something left in them that the viewer hasn't hidden, and those with nothing. */
    class Leftovers(private val hidden: HiddenLanguages) {
        private val left = HashSet<String>()
        private val seen = HashSet<String>()

        fun add(rows: List<LanguageRow>) {
            for (row in rows) {
                val category = AppSettings.categoryKey(row.sourceId, row.categoryId)
                if (category in left) continue
                if (hidden.hides(row)) seen += category else left += category
            }
        }

        /** The categories where all that turned up is hidden, as [AppSettings.categoryKey]s. */
        fun emptied(): Set<String> = seen - left
    }
}
