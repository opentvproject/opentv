/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.db.LanguageRow
import app.opentv.data.parser.LanguageDetector
import app.opentv.data.repo.LanguageFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The detector skips a regex when its first or last character shows it cannot match. These pin the edges of
 * those checks: each answer is what the regexes alone give, so a speed-up never changes what gets hidden.
 */
class LanguageFastPathTest {

    private fun d(title: String) = LanguageDetector.detect(title)

    @Test fun leadingWhitespaceBeforeATag() {
        assertEquals("en", d("  EN - Barbie"))
        assertEquals("en", d("\tEN| Barbie"))
        assertEquals("en", d(" (EN) Barbie"))
    }

    @Test fun aTagIsTwoOrThreeLettersNotAWord() {
        assertEquals("en", d("EN-Barbie"))
        assertEquals("en", d("ENG | Barbie"))
        assertNull(d("Dune - Part Two"))
        assertNull(d("EN"))
        assertNull(d("ENGL - Barbie"))
    }

    @Test fun trailingTagWithTrailingSpace() {
        assertEquals("fr", d("Amélie [FR]  "))
        assertEquals("fr", d("Movie (FR)"))
        assertNull(d("Movie (FRAN)"))
        assertNull(d("Movie [it]"))
    }

    @Test fun scriptDecisionsUnchangedForMixedText() {
        assertEquals("ko", d("포켓몬스터 Go"))
        assertNull(d("Pokémon 포켓몬"))
        assertNull(d("Parasite"))
        assertEquals(LanguageDetector.SCRIPT_CYRILLIC, d("Первый канал"))
    }

    @Test fun pagedCensusEqualsWholeCensus() {
        fun row(id: Long, name: String) = LanguageRow(id, 1L, null, name)
        val channels = listOf(row(1, "EN - A"), row(2, "FR - B"), row(3, "EN - C"), row(4, "Plain"), row(5, "[FR] D"))
        val movies = listOf(row(1, "DE| M"), row(2, "EN - N"))
        val whole = LanguageFilter.census(channels, movies, emptyList(), emptyMap(), emptyMap(), emptyMap())

        val paged = LanguageFilter.Census()
        channels.chunked(2).forEach { paged.add(LanguageFilter.Kind.CHANNEL, it, emptyMap()) }
        movies.chunked(1).forEach { paged.add(LanguageFilter.Kind.MOVIE, it, emptyMap()) }
        assertEquals(whole, paged.result())
        assertEquals(listOf("en", "fr", "de"), whole.map { it.language })
        assertEquals(2, whole.first { it.language == "en" }.channels)
    }

    @Test fun hiddenIdsAreWhatFilterDrops() {
        val rows = listOf(LanguageRow(1, 1L, null, "EN - A"), LanguageRow(2, 1L, null, "FR - B"), LanguageRow(3, 1L, null, "Plain"))
        assertEquals(listOf(2L), LanguageFilter.hiddenIds(rows, setOf("fr"), emptyMap()))
        assertEquals(emptyList<Long>(), LanguageFilter.hiddenIds(rows, emptySet(), emptyMap()))
    }

    @Test fun filterWithoutCategoryNamesStillUsesTitleTags() {
        val items = listOf("EN - A", "FR - B", "Plain")
        val out = LanguageFilter.filter(items, setOf("fr"), emptyMap(), { 1L }, { null }, { it })
        assertEquals(listOf("EN - A", "Plain"), out)
    }
}
