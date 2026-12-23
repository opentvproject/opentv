/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import app.opentv.core.SearchFold
import app.opentv.data.parser.ChannelNameNormalizer
import java.util.Locale

/**
 * A title or a category taken apart into words, without capitals and accents, that still knows what
 * stood between them: "Fußball: Köln - Bremen" is not the same to the sports page as "Fußball in Köln".
 */
internal class GuideWords private constructor(
    private val words: List<String>,
    private val gaps: ByteArray,
    private val capital: BooleanArray,
) {
    val size: Int get() = words.size

    operator fun get(index: Int): String = words[index]

    /** Whether more than a space comes before word [index]. The two ends of the text count as well. */
    fun partedAt(index: Int): Boolean = index <= 0 || index >= size || gaps[index] != SPACE

    /** Whether a dash with room around it comes before word [index]. */
    fun dashAt(index: Int): Boolean = index in 1 until size && gaps[index] == DASH

    /** Whether "×" or "@" comes before word [index]. */
    fun againstAt(index: Int): Boolean = index in 1 until size && gaps[index] == AGAINST

    /** Whether word [index] is written like a name: with a capital, a number, or in a script without capitals. */
    fun couldBeName(index: Int): Boolean = capital[index]

    /** The words from [from] up to [until], with single spaces. */
    fun joined(from: Int, until: Int): String = words.subList(from, until).joinToString(" ")

    companion object {
        private const val SPACE: Byte = 0
        private const val DASH: Byte = 1
        private const val MARK: Byte = 2
        private const val AGAINST: Byte = 3

        fun of(text: String): GuideWords {
            // Some guides end their titles in ᴸᶦᵛᵉ or ᴿ.
            val plain = if (text.any { it.code > 127 }) ChannelNameNormalizer.foldSuperscripts(text) else text
            val words = ArrayList<String>()
            val gaps = ArrayList<Byte>()
            val capital = ArrayList<Boolean>()
            var end = 0
            var at = 0
            while (at < plain.length) {
                if (!plain[at].isPartOfWord()) {
                    at++
                    continue
                }
                val start = at
                while (at < plain.length && plain[at].isPartOfWord()) at++
                gaps += if (words.isEmpty()) SPACE else gap(plain, end, start, afterAbbreviation = words.last().length <= 2)
                words += fold(plain.substring(start, at))
                capital += !plain[start].isLowerCase()
                end = at
            }
            return GuideWords(words, gaps.toByteArray(), capital.toBooleanArray())
        }

        /** One word, or a few, the way they are compared. */
        fun fold(word: String): String =
            (if (word.all { it.code < 128 }) word.lowercase(Locale.ROOT) else SearchFold.fold(word)).replace("ß", "ss")

        private fun gap(text: String, from: Int, until: Int, afterAbbreviation: Boolean): Byte {
            var dash = false
            var room = false
            for (i in from until until) {
                when (val ch = text[i]) {
                    '×', '@' -> return AGAINST
                    '-', '–', '—', '−' -> dash = true
                    // "St. Pauli" and "1. FC Köln" are one name each; "Футбол. Кубок" is two things.
                    '.' -> if (!afterAbbreviation && i + 1 < text.length && text[i + 1].isWhitespace()) return MARK
                    '\'', '’', '&', '+', '"', '“', '”', '„', '«', '»' -> Unit
                    else -> if (ch.isWhitespace()) room = true else return MARK
                }
            }
            return if (dash && room) DASH else SPACE
        }

        /** The vowel signs of Hindi and its neighbours are marks, not letters, and still inside a word. */
        fun Char.isPartOfWord(): Boolean =
            if (code < 128) {
                this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
            } else {
                isLetterOrDigit() || category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK
            }
    }
}
