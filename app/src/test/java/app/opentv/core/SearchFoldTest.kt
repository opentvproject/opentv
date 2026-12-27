/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFoldTest {

    @Test
    fun `accents and case are ignored both ways`() {
        assertTrue(SearchFold.matches("Örümcek Adam", "orumcek"))
        assertTrue(SearchFold.matches("Örümcek Adam", "ÖRÜMCEK"))
        assertTrue(SearchFold.matches("ORUMCEK", "örümcek"))
        assertTrue(SearchFold.matches("Pokémon", "pokemon"))
        assertTrue(SearchFold.matches("BBC One", " bbc "))
        assertFalse(SearchFold.matches("BBC One", "bbq"))
        assertFalse(SearchFold.matches(null, "bbc"))
    }

    @Test
    fun `Turkish dotted and dotless i all meet`() {
        assertTrue(SearchFold.matches("İstanbul", "istanbul"))
        assertTrue(SearchFold.matches("ISPARTA", "ısparta"))
        assertTrue(SearchFold.matches("Kırmızı", "KIRMIZI"))
    }

    @Test
    fun `prepared matcher works across ASCII and accented candidates`() {
        val matches = SearchFold.matcher(" POKÉMON ")
        assertTrue(matches("Pokemon"))
        assertTrue(matches("New Pokémon Movie"))
        assertFalse(matches("Poker"))
        assertFalse(matches(null))
        assertEquals("bbc one 4k", SearchFold.fold("BBC One 4K"))
    }

    @Test
    fun `the loose pattern keeps only letters that have no relatives`() {
        assertEquals("bb_", SearchFold.likePattern("bbc"))
        assertEquals("___m_ 4_", SearchFold.likePattern("Örümc 4k"))
        assertEquals("5__", SearchFold.likePattern("5%_"))
    }

    @Test
    fun `the loose pattern is as long as the folded text it must find`() {
        for (word in listOf("Örümcek", "İstanbul", "Pokémon", "Łódź")) {
            assertEquals(word.length, SearchFold.likePattern(SearchFold.fold(word)).length)
        }
    }
}
