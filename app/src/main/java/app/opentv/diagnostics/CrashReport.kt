/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import app.opentv.core.ProjectInfo
import java.net.URLEncoder

/**
 * The address under which GitHub opens the project's bug form with a note of [CrashNotes] filled in.
 * Nothing is published by opening it: whoever does so reads it through there, and sends it or doesn't.
 */
object CrashReport {

    /** For the browser on the same device. */
    fun link(note: String): String = link(note, note.lines().drop(1), LONGEST_LINK)

    /**
     * For a phone's camera, off a television. The more there is in such a code, the finer it gets, so this
     * leaves out what has a box of its own, and tells a place in the code in as few letters as will do.
     */
    fun shortLink(note: String): String = link(note, essence(note.lines().drop(LINES_WITH_A_BOX)), LONGEST_CODE)

    private fun link(note: String, lines: List<String>, longest: Int): String = buildString {
        val head = note.lines()
        append(ProjectInfo.ISSUES_URL).append("/new?template=bug_report.yml")
        append("&title=").append(encoded("Crash: ${head.first().take(MOST_OF_A_TITLE)}"))
        append("&version=").append(encoded(head.getOrElse(1) { "" }.removePrefix("OpenTV ")))
        append("&device=").append(encoded(head.getOrElse(2) { "" }))
        append("&logs=")
        for (line in lines) {
            val more = encoded(line + "\n")
            if (length + more.length > longest) break
            append(more)
        }
    }

    /**
     * Of the places, the first few of every error and those in the app itself: the way there is mostly Android's
     * own. The one before a place in the app stays too. It says what the app had asked for, and where it is a
     * step that R8 has put in between, the app's line number can't be told without it.
     */
    private fun essence(lines: List<String>): List<String> {
        var elsewhere = 0
        val places = lines.map(PLACE::matchEntire)
        fun inTheApp(place: MatchResult?) = place != null && place.groupValues[1].startsWith("app.opentv.")
        return lines.withIndex().mapNotNull { (at, line) ->
            val place = places[at]
            if (place == null) {
                elsewhere = 0
                return@mapNotNull line.trim().takeUnless { it.isEmpty() || it.startsWith("... ") }
            }
            val (where, number) = place.destructured
            if (!inTheApp(place) && elsewhere++ >= PLACES_ELSEWHERE && !inTheApp(places.getOrNull(at + 1))) return@mapNotNull null
            if (number.isEmpty()) where else "$where:$number"
        }
    }

    private fun encoded(text: String): String = URLEncoder.encode(text, "UTF-8")

    /** "    at app.opentv.ui.MainScreenKt.Rail(MainScreen.kt:120)", which becomes "app.opentv.ui.MainScreenKt.Rail:120". */
    private val PLACE = Regex("""\s*at ([\w.$<>-]+)\([^():]*(?::(\d+))?\)""")
    private const val PLACES_ELSEWHERE = 2

    /** What it was, the version and the device. */
    private const val LINES_WITH_A_BOX = 3
    private const val MOST_OF_A_TITLE = 90

    /** What GitHub takes is a little over 8,000. */
    private const val LONGEST_LINK = 7_000
    private const val LONGEST_CODE = 700
}
