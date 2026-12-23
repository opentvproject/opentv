/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import app.opentv.sports.GuideWords.Companion.isPartOfWord
import java.util.Locale

/** One entry of [SportsWords]. */
internal class Phrase(val words: List<String>, val clue: Clue, val sport: Sport?)

/** A [phrase] met in a text: words [from] up to [until]. */
internal class Found(val phrase: Phrase, val from: Int, val until: Int) {
    val clue: Clue get() = phrase.clue
    val sport: Sport? get() = phrase.sport
}

/** Finds the phrases of [SportsWords] in a text. */
internal object Phrasebook {

    private const val NUMBER = "#"
    private const val YEAR = "####"

    val phrases: List<Phrase> = buildList {
        fun of(clue: Clue, sport: Sport?, list: String) {
            for (entry in list.split(',', '\n')) if (entry.isNotBlank()) add(phrase(entry, clue, sport))
        }
        SportsWords.NAMES.forEach { (sport, list) -> of(Clue.NAME, sport, list) }
        of(Clue.SPORT, Sport.OTHER, SportsWords.SPORT)
        SportsWords.NAMES_IN_CATEGORY.forEach { (sport, list) -> of(Clue.NAME_IN_CATEGORY, sport, list) }
        SportsWords.EVENTS.forEach { (sport, list) -> of(Clue.EVENT, sport, list) }
        SportsWords.EVENTS_ALONE.forEach { (sport, list) -> of(Clue.EVENT_ALONE, sport, list) }
        SportsWords.SHOWS.forEach { (sport, list) -> of(Clue.SHOW, sport, list) }
        of(Clue.HINT, null, SportsWords.HINTS)
        of(Clue.FOLLOWS, null, SportsWords.FOLLOWERS)
        of(Clue.AGAINST, null, SportsWords.AGAINST)
        of(Clue.LIVE, null, SportsWords.LIVE)
        of(Clue.REPEAT, null, SportsWords.REPEATS)
        of(Clue.NEWS, null, SportsWords.NEWS)
        of(Clue.NOT_SPORT, null, SportsWords.NOT_SPORT)
        of(Clue.RULES_OUT, null, SportsWords.RULED_OUT)
    }

    private fun phrase(entry: String, clue: Clue, sport: Sport?): Phrase {
        val text = entry.trim()
        if (text.any { it.isUnspaced() }) return Phrase(listOf(text.lowercase(Locale.ROOT)), clue, sport)
        val words = text.split(' ').flatMap { part ->
            if (part == NUMBER || part == YEAR) listOf(part) else GuideWords.of(part).let { w -> List(w.size) { w[it] } }
        }
        return Phrase(words, clue, sport)
    }

    /** By their first word, the longest first. */
    private val spaced: Map<String, List<Phrase>> =
        phrases.filter { !it.isUnspaced }.groupBy { it.words.first() }
            .mapValues { (_, list) -> list.sortedByDescending { it.words.size } }

    /** Written without spaces, so there are no whole words to compare. The longest first. */
    private val unspaced: List<Phrase> =
        phrases.filter { it.isUnspaced }.sortedByDescending { it.words.first().length }

    private val Phrase.isUnspaced: Boolean get() = words.first().any { it.isUnspaced() }

    /** The phrases of [words], left to right, none inside another. */
    fun find(words: GuideWords, inCategory: Boolean = false): List<Found> {
        val found = ArrayList<Found>()
        var at = 0
        while (at < words.size) {
            val phrase = spaced[words[at]]
                ?.firstOrNull { (inCategory || it.clue != Clue.NAME_IN_CATEGORY) && it.isAt(at, words) }
            if (phrase == null) {
                at++
            } else {
                found += Found(phrase, at, at + phrase.words.size)
                at += phrase.words.size
            }
        }
        return found
    }

    /** The phrases of [text] in the scripts that don't put spaces between words. */
    fun findUnspaced(text: String): List<Phrase> {
        if (text.none { it.isUnspaced() }) return emptyList()
        var left = text.lowercase(Locale.ROOT)
        return unspaced.filter { phrase ->
            val word = phrase.words.first()
            // Taken out once found: the sign for football is in the one for American football too.
            (word in left).also { if (it) left = left.replace(word, "\n") }
        }
    }

    private fun Phrase.isAt(at: Int, text: GuideWords): Boolean {
        if (at + words.size > text.size) return false
        for (i in words.indices) {
            if (i > 0 && text.partedAt(at + i)) return false
            val word = text[at + i]
            val same = when (words[i]) {
                NUMBER -> word.all { it.isDigit() }
                YEAR -> word.length == YEAR.length && word.all { it.isDigit() }
                else -> words[i] == word
            }
            if (!same) return false
        }
        return true
    }

    /**
     * Whether there is any point in taking [text] apart. Most of a guide is not sport, and this looks
     * at a few hundred thousand titles in a second or two on a slow box, without making any garbage.
     */
    fun mayHold(text: String): Boolean {
        var hash = 0
        var length = 0
        var plain = true
        for (i in 0..text.length) {
            val ch = if (i < text.length) text[i] else ' '
            if (ch.code >= 128) {
                if (ch.isUnspaced()) return true
                plain = false
            }
            if (ch.isPartOfWord()) {
                hash = 31 * hash + (if (ch in 'A'..'Z') ch + ('a' - 'A') else ch).code
                length++
            } else {
                if (length > 0 && plain && telling.binarySearch(hash) >= 0) return true
                if (length > 0 && !plain) {
                    // Accents and other alphabets are rarer: such a word is folded properly.
                    val word = GuideWords.fold(text.substring(i - length, i))
                    if (telling.binarySearch(word.hashCode()) >= 0) return true
                }
                hash = 0
                length = 0
                plain = true
            }
        }
        return false
    }

    /** The hashes of one word at least out of every phrase that says anything about sport. */
    private val telling: IntArray by lazy {
        val clues = setOf(Clue.NAME, Clue.SPORT, Clue.EVENT, Clue.EVENT_ALONE, Clue.SHOW, Clue.HINT)
        val (single, several) = phrases.filter { it.clue in clues && !it.isUnspaced }.partition { it.words.size == 1 }
        val words = single.mapTo(HashSet()) { it.words.first() }
        for (phrase in several) {
            // "Sports news" is found by "sports" already, and a guide is full of "news".
            if (phrase.words.none { it in words }) {
                // Otherwise the last word tells most ("tour de France", "the Ashes"), if it is a word ("serie A").
                words += phrase.words.lastOrNull { it.length > 2 && it != YEAR } ?: phrase.words.first()
            }
        }
        words.mapTo(sortedSetOf()) { it.hashCode() }.toIntArray()
    }

    /** Whether this is from a script without spaces between words: Thai, Chinese, Japanese, or Korean's joined words. */
    private fun Char.isUnspaced(): Boolean =
        this in '\u0E00'..'\u0E7F' || this in '\u3040'..'\u30FF' || this in '\u3400'..'\u9FFF' || this in '\uAC00'..'\uD7AF'
}
