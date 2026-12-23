/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

/**
 * What a station says is playing, made fit to read, or null when it says nothing worth showing.
 *
 * Most stations send one line, "Artist - Title" (ICY); HLS ones may send the two apart (ID3). Between
 * songs, or always, many send their own name, a lone dash or an address instead.
 */
internal fun songTitle(artist: CharSequence?, title: CharSequence?, station: String): String? {
    val by = tidy(artist)
    val what = tidy(title)
    val line = when {
        what.isEmpty() -> by
        by.isEmpty() || what.contains(by, ignoreCase = true) -> what
        else -> "$by - $what"
    }
    if (line.none { it.isLetterOrDigit() } || line.contains("://")) return null
    val name = station.trim()
    if (line.split(" - ").all { it.equals(name, ignoreCase = true) }) return null
    return line
}

private fun tidy(text: CharSequence?): String {
    var line = text?.toString().orEmpty()
    // One large US network wraps the title in its advertising system's own fields.
    WRAPPED.find(line)?.let { line = it.groupValues[1] + it.groupValues[2] }
    for ((code, char) in ENTITIES) line = line.replace(code, char, ignoreCase = true)
    return line.replace(BLANKS, " ").trim(' ', '-', '–', '|', '~', '*').take(MAX_LENGTH)
}

private val WRAPPED = Regex("""^(.*?)\btext="([^"]*)".*$""", RegexOption.DOT_MATCHES_ALL)
private val BLANKS = Regex("""[\s\p{Cntrl}]+""")
private val ENTITIES = listOf(
    "&quot;" to "\"", "&#34;" to "\"", "&apos;" to "'", "&#39;" to "'", "&#039;" to "'",
    "&lt;" to "<", "&gt;" to ">", "&amp;" to "&",
)
private const val MAX_LENGTH = 200
