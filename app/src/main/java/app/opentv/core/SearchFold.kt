/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import java.text.Normalizer
import java.util.Locale

/**
 * Search that ignores case and accents in every alphabet, so "orumcek" finds "Örümcek" and
 * "pokemon" finds "Pokémon".
 *
 * SQLite's `LIKE` only folds case for A–Z and knows nothing of accents, and Android's SQLite can't
 * be taught a new function. So the database is asked a deliberately loose question — every letter
 * that might be written another way becomes a one-character wildcard ([likePattern]) — and the
 * rows it hands back are checked properly here ([matches]).
 */
object SearchFold {

    /** [text] lower-cased with its accents removed: "Örümcek" and "ORUMCEK" both give "orumcek". */
    fun fold(text: String): String {
        if (text.all { it.code < 128 }) return text.lowercase(Locale.ROOT)
        val out = StringBuilder(text.length)
        for (ch in Normalizer.normalize(text, Normalizer.Form.NFD)) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            out.append(
                when (ch) {
                    'ı', 'İ' -> 'i'
                    'ø', 'Ø' -> 'o'
                    'ł', 'Ł' -> 'l'
                    'đ', 'Đ' -> 'd'
                    else -> ch
                },
            )
        }
        return out.toString().lowercase(Locale.ROOT)
    }

    /** Letters and digits only, for telling whether two names are the same: "Fast & Furious", "FAST AND FURIOUS!". */
    fun plain(name: String): String = fold(name.replace("&", " and ")).filter { it.isLetterOrDigit() }

    /** Whether [text] contains [query] once case and accents are set aside. */
    fun matches(text: String?, query: String): Boolean =
        text != null && fold(text).contains(fold(query.trim()))

    /** Fold the query once, not once for every candidate in a catalogue. */
    fun matcher(query: String): (String?) -> Boolean {
        val folded = fold(query.trim())
        return { text -> text != null && fold(text).contains(folded) }
    }

    /**
     * The body of a `LIKE` pattern that can't miss a row [matches] would accept: letters with no
     * accented or oddly-cased relatives stay as typed, everything else matches any one character.
     */
    fun likePattern(query: String): String = buildString {
        for (ch in query.trim()) {
            append(if (ch.code < 128 && (ch.isDigit() || ch == ' ' || ch.lowercaseChar() in PLAIN)) ch else '_')
        }
    }

    /** ASCII letters that are only ever themselves, in either case. */
    private const val PLAIN = "bfmpqvwx"
}
