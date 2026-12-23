/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

/**
 * Which of a programme's categories is kept. A guide can file a match under "Series", "Sports" and
 * "Football", in any order, and only one of them is stored: the one that says most about the sport, or
 * the first where it isn't sport.
 *
 * One of these reads one guide. The same few hundred combinations come back all the way through.
 */
internal class CategoryChoice {
    private val made = HashMap<Pair<List<String>, Boolean>, String?>()

    /** @param markedAsSport the guide has a mark of its own for sport, and it is set. */
    fun of(categories: List<String>, markedAsSport: Boolean = false): String? =
        if (categories.size < 2 && !markedAsSport) {
            categories.firstOrNull()
        } else {
            made.getOrPut(categories to markedAsSport) { choose(categories, markedAsSport) }
        }

    private fun choose(categories: List<String>, markedAsSport: Boolean): String? {
        // The mark is one more category, and no more than the others does it make sport of a drama about it.
        val mark = if (markedAsSport) listOf(SPORTS) else emptyList()
        if (SportsDetector.fileUnder((mark + categories).joinToString("/")).kind != Filing.Kind.SPORT) return categories.firstOrNull()
        val sports = (categories + mark).map { it to SportsDetector.fileUnder(it) }.filter { (_, filing) -> filing.kind == Filing.Kind.SPORT }
        // A magazine about football first: beside the matches it would look like one.
        val telling = sports.firstOrNull { (_, filing) -> filing.repeat }
            ?: sports.firstOrNull { (_, filing) -> filing.sport != Sport.OTHER }
            ?: sports.firstOrNull()
        return telling?.first ?: categories.firstOrNull()
    }

    private companion object {
        const val SPORTS = "Sports"
    }
}
