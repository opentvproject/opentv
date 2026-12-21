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

    /**
     * Counts what each detectable language holds. Undetectable items are not listed: they are never hidden,
     * so there is nothing to choose about them.
     */
    fun census(
        channels: List<app.opentv.data.db.LanguageRow>,
        movies: List<app.opentv.data.db.LanguageRow>,
        shows: List<app.opentv.data.db.LanguageRow>,
        live: Map<String, String>,
        movieCats: Map<String, String>,
        showCats: Map<String, String>,
    ): List<Stat> {
        class Acc { var c = 0; var m = 0; var s = 0; val samples = LinkedHashSet<String>() }
        val acc = LinkedHashMap<String, Acc>()
        fun add(rows: List<app.opentv.data.db.LanguageRow>, cats: Map<String, String>, bump: (Acc) -> Unit) {
            for (r in rows) {
                val lang = LanguageDetector.detect(r.name, cats[AppSettings.categoryKey(r.sourceId, r.categoryId)]) ?: continue
                val a = acc.getOrPut(lang) { Acc() }
                bump(a)
                if (a.samples.size < SAMPLE_COUNT) a.samples += r.name
            }
        }
        add(channels, live) { it.c++ }
        add(movies, movieCats) { it.m++ }
        add(shows, showCats) { it.s++ }
        return acc.map { (l, a) -> Stat(l, a.c, a.m, a.s, a.samples.toList()) }
            .sortedWith(compareByDescending<Stat> { it.total }.thenBy { it.language })
    }

    const val SAMPLE_COUNT = 3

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
        return items.filterNot {
            val inCategory = categoryLanguages[AppSettings.categoryKey(sourceId(it), categoryId(it))]
            LanguageDetector.isHidden(LanguageDetector.detect(title(it), inCategory), hidden)
        }
    }
}
