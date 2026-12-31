/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.AppSettings
import app.opentv.data.model.Category
import app.opentv.data.parser.LanguageDetector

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

    /** Which table a census page came from. */
    enum class Kind { CHANNEL, MOVIE, SHOW }

    /**
     * Counts what each detectable language holds, a page of rows at a time so the whole catalogue never has
     * to sit in memory at once (a large library is 100,000+ titles, and a Fire Stick has about 1.8 GB).
     * Undetectable items are not listed: they are never hidden, so there is nothing to choose about them.
     */
    class Census {
        private class Acc { var c = 0; var m = 0; var s = 0; val samples = LinkedHashSet<String>() }
        private val acc = LinkedHashMap<String, Acc>()

        fun add(kind: Kind, rows: List<app.opentv.data.db.LanguageRow>, categoryLanguages: Map<String, String>) {
            val noCategories = categoryLanguages.isEmpty()
            for (r in rows) {
                val inCategory = if (noCategories) null else categoryLanguages[AppSettings.categoryKey(r.sourceId, r.categoryId)]
                val lang = LanguageDetector.detect(r.name, inCategory) ?: continue
                val a = acc.getOrPut(lang) { Acc() }
                when (kind) { Kind.CHANNEL -> a.c++; Kind.MOVIE -> a.m++; Kind.SHOW -> a.s++ }
                if (a.samples.size < SAMPLE_COUNT) a.samples += r.name
            }
        }

        fun result(): List<Stat> =
            acc.map { (l, a) -> Stat(l, a.c, a.m, a.s, a.samples.toList()) }
                .sortedWith(compareByDescending<Stat> { it.total }.thenBy { it.language })
    }

    /** [Census] over lists already in memory: for tests and small inputs. */
    fun census(
        channels: List<app.opentv.data.db.LanguageRow>,
        movies: List<app.opentv.data.db.LanguageRow>,
        shows: List<app.opentv.data.db.LanguageRow>,
        live: Map<String, String>,
        movieCats: Map<String, String>,
        showCats: Map<String, String>,
    ): List<Stat> = Census().apply {
        add(Kind.CHANNEL, channels, live)
        add(Kind.MOVIE, movies, movieCats)
        add(Kind.SHOW, shows, showCats)
    }.result()

    const val SAMPLE_COUNT = 3

    /** Ids of [rows] in a hidden language: the same decision as [filter], for a caller that holds ids, not rows. */
    fun hiddenIds(rows: List<app.opentv.data.db.LanguageRow>, hidden: Set<String>, categoryLanguages: Map<String, String>): List<Long> {
        if (hidden.isEmpty() || rows.isEmpty()) return emptyList()
        val kept = filter(rows, hidden, categoryLanguages, { it.sourceId }, { it.categoryId }, { it.name }).mapTo(HashSet()) { it.id }
        return rows.mapNotNull { r -> r.id.takeIf { it !in kept } }
    }

    /**
     * [items] without those in a hidden language. Returns [items] itself, untouched, when nothing is hidden,
     * so the default (no languages hidden) costs nothing.
     */
    fun <T> filter(
        items: List<T>,
        hidden: Set<String>,
        categoryLanguages: Map<String, String>,
        sourceId: (T) -> Long,
        categoryId: (T) -> String?,
        title: (T) -> String,
    ): List<T> {
        if (hidden.isEmpty() || items.isEmpty()) return items
        // No category names a language: skip building a "source|category" key string for every item.
        val noCategories = categoryLanguages.isEmpty()
        val kept = ArrayList<T>(items.size)
        for (item in items) {
            val inCategory = if (noCategories) null else categoryLanguages[AppSettings.categoryKey(sourceId(item), categoryId(item))]
            if (!LanguageDetector.isHidden(LanguageDetector.detect(title(item), inCategory), hidden)) kept += item
        }
        return kept
    }
}
