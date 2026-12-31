/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.LanguageDetector
import app.opentv.data.parser.LanguageDetector.SCRIPT_ARABIC
import app.opentv.data.parser.LanguageDetector.SCRIPT_CYRILLIC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageDetectorTest {

    private fun d(title: String, category: String? = null) =
        LanguageDetector.detect(title, LanguageDetector.ofCategory(category))

    @Test fun leadingTags() {
        assertEquals("en", d("EN - Barbie (2023)"))
        assertEquals("fr", d("[FR] Amélie"))
        assertEquals("de", d("DE| RTL"))
        assertEquals("pt", d("BR - Cidade de Deus"))
    }

    @Test fun trailingTag() {
        assertEquals("ko", d("Our Sticky Love (2026) (KR)"))
    }

    @Test fun ambiguousOrWordTagsAreNotTrusted() {
        assertNull(d("AR| Some Channel"))          // Arabic or Argentina
        assertNull(d("IT: Chapter Two"))           // a real title
        assertNull(d("NO - Time to Die"))
        assertNull(d("FBI: Most Wanted"))
        assertNull(d("TED - Talks"))
        assertEquals("it", d("IT| Rai Uno"))       // a pipe is a provider tag
    }

    @Test fun untaggedLatinTitleIsUnknown() {
        assertNull(d("Parasite"))
        assertNull(d("Le Fabuleux Destin d'Amélie Poulain"))
    }

    @Test fun categoryName() {
        assertEquals("ar", LanguageDetector.ofCategory("Arabic Movies"))
        assertEquals("de", LanguageDetector.ofCategory("Deutsch Filme"))
        assertEquals("fr", d("Amélie", "FR| Films"))
        assertNull(LanguageDetector.ofCategory("English-French Movies"))
        assertNull(LanguageDetector.ofCategory("Action"))
    }

    @Test fun conflictKeepsTheItem() {
        assertNull(d("EN - Barbie", "FR| Films"))
    }

    @Test fun unambiguousScripts() {
        assertEquals("ko", d("기생충"))
        assertEquals("th", d("ภาพยนตร์ไทย"))
        assertEquals("el", d("Ελληνική ταινία"))
        assertEquals("ja", d("千と千尋のカミカクシ"))
    }

    @Test fun sharedScriptsAreGroupsNotGuesses() {
        assertEquals(SCRIPT_CYRILLIC, d("Звезда"))
        assertEquals(SCRIPT_ARABIC, d("الجزيرة"))
        // A language word in the category narrows the group instead of conflicting with it.
        assertEquals("ru", d("Звезда", "Russian Movies"))
    }

    @Test fun mostlyLatinTitleWithAForeignWordIsNotThatScript() {
        assertNull(d("Pokémon Мир"))
    }

    @Test fun hidingAGroupHidesItsLanguages() {
        assertTrue(LanguageDetector.isHidden("ru", setOf(SCRIPT_CYRILLIC)))
        assertTrue(LanguageDetector.isHidden("fr", setOf("fr")))
        assertFalse(LanguageDetector.isHidden(null, setOf("fr")))
        assertFalse(LanguageDetector.isHidden("fr", emptySet()))
    }

    @Test fun nothingHiddenReturnsTheSameList() {
        val items = listOf("EN - A", "FR - B")
        val out = app.opentv.data.repo.LanguageFilter.filter(items, emptySet(), emptyMap(), { 1L }, { null }, { it })
        assertSame(items, out)
        val filtered = app.opentv.data.repo.LanguageFilter.filter(items, setOf("fr"), emptyMap(), { 1L }, { null }, { it })
        assertEquals(listOf("EN - A"), filtered)
    }
}
