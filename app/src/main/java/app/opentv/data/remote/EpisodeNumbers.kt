/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.Episode

/**
 * Which episode is which, for the panels that leave the numbers out or send the same 0 with every one.
 *
 * A show's page puts its episodes in the order of their numbers, and the player finds the next one by
 * them. All alike, the rest of the season would be passed over.
 */
internal object EpisodeNumbers {
    private const val NONE = -1

    /** The number in what a panel sends as one: "5", "05", or "5-6" for two episodes in one file. */
    fun read(text: String?): Int =
        text?.let { it.toIntOrNull() ?: DIGITS.find(it)?.value?.toIntOrNull() }?.coerceAtLeast(NONE) ?: NONE

    /**
     * [episodes], each with a number. One that came without has it in its title, or else follows the one
     * it is listed after.
     */
    fun completed(episodes: List<Episode>): List<Episode> = episodes.groupBy { it.season }.values.flatMap(::completedSeason)

    private fun completedSeason(episodes: List<Episode>): List<Episode> {
        // What was shown before the first episode. More than one of them, and it means nothing.
        val zeroth = episodes.singleOrNull { it.episodeNumber == 0 }?.takeIf { episodes.size > 1 }
        // The same in all of them, it is no number but part of a name: "E4".
        val inTitles = episodes.map { inTitle(it.title) }.takeIf { it.size == 1 || it.distinct().size > 1 }
        val numbers = episodes.mapIndexed { at, episode ->
            episode.episodeNumber.takeIf { it > 0 } ?: inTitles?.get(at) ?: 0.takeIf { episode === zeroth }
        }
        val taken = numbers.filterNotNullTo(HashSet())
        var before = 0
        return episodes.zip(numbers) { episode, known ->
            val number = known ?: (before + 1).takeIf { it !in taken } ?: (taken.max() + 1)
            taken += number
            before = number
            episode.copy(episodeNumber = number)
        }
    }

    private fun inTitle(title: String): Int? =
        IN_TITLE.firstNotNullOfOrNull { it.find(title)?.groupValues?.get(1)?.toIntOrNull() }

    private val DIGITS = Regex("""\d{1,5}""")

    /** "S01E05", or else "1x05", or else "E05", "Ep. 5" and "Episode 5". */
    private val IN_TITLE = listOf(
        """\bs\d{1,4}\W{0,3}e(\d{1,4})(?!\d)""",
        """\b\d{1,2}x(\d{2,3})\b""",
        """\be(?:p(?:isode)?)?[ .]{0,2}(\d{1,4})\b""",
    ).map { it.toRegex(RegexOption.IGNORE_CASE) }
}
