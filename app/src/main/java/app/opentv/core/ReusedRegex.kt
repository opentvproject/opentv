/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * A [Regex] for names that come by the ten thousand: of channels, of films, of lines in a playlist.
 *
 * Every search with a Regex makes a Matcher. On Android a Matcher takes about a kilobyte outside of the
 * app's heap as well, and gives it back when the garbage collector gets round to it. The names of 15,000
 * channels came to 140 MB within a second, more than some televisions have left (#236). Here every thread
 * has one Matcher, and uses it over and over.
 */
class ReusedRegex(private val pattern: Pattern) {

    constructor(pattern: String, vararg options: RegexOption) : this(Regex(pattern, options.toSet()).toPattern())

    private val matchers = object : ThreadLocal<Matcher>() {
        override fun initialValue(): Matcher = pattern.matcher("")
    }

    /** What was found, as in a [MatchResult]: the whole of it, then the groups, "" for those that took no part. */
    class Match(val groupValues: List<String>, val range: IntRange) {
        val value: String get() = groupValues[0]
    }

    fun matches(text: CharSequence): Boolean = search(text) { matches() }

    fun containsMatchIn(text: CharSequence): Boolean = search(text) { find() }

    fun matchEntire(text: CharSequence): Match? = search(text) { if (matches()) found() else null }

    fun find(text: CharSequence): Match? = search(text) { if (find()) found() else null }

    fun findAll(text: CharSequence): List<Match> = search(text) { buildList { while (this@search.find()) add(found()) } }

    /** [replacement] can name groups of the pattern: `$1`. */
    fun replace(text: String, replacement: String): String = search(text) { if (find()) replaceAll(replacement) else text }

    private fun Matcher.found() = Match(List(groupCount() + 1) { group(it).orEmpty() }, start() until end())

    private inline fun <T> search(text: CharSequence, what: Matcher.() -> T): T {
        val matcher = checkNotNull(matchers.get())
        matcher.reset(text)
        return try {
            matcher.what()
        } finally {
            matcher.reset("")
        }
    }
}
