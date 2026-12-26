/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import app.opentv.data.model.Episode
import app.opentv.data.model.PlaybackPosition

/** The episode to carry on with, and whether it has been [begun]. */
internal data class NextUp<E>(
    val episode: E,
    val begun: Boolean,
    /** Whether it still lies ahead of them. If not, it is one they passed over, or the beginning. */
    val ahead: Boolean = true,
)

/**
 * Where a viewer is in a show: the episode they left part-way, or else the first unwatched one after
 * the last they finished. With nothing watched yet, or nothing left to watch, that is the beginning,
 * unless they are watching all of it again.
 *
 * What was watched last decides, not what comes first: whoever starts at season three, or has only
 * ticked what they saw elsewhere, isn't sent back to an episode they passed over.
 *
 * @param positions by media key, as in the database.
 */
internal fun nextUp(episodes: List<Episode>, positions: Map<String, PlaybackPosition>): NextUp<Episode>? =
    nextUp(episodes, positions, keyOf = { "ep:${it.id}" }, seasonOf = { it.season }, numberOf = { it.episodeNumber })

/** The same for episodes that aren't a provider's. */
internal fun <E> nextUp(
    episodes: List<E>,
    positions: Map<String, PlaybackPosition>,
    keyOf: (E) -> String,
    seasonOf: (E) -> Int,
    numberOf: (E) -> Int,
): NextUp<E>? {
    fun position(episode: E) = positions[keyOf(episode)]
    fun offer(episode: E, ahead: Boolean) =
        NextUp(episode, begun = position(episode).let { it != null && !it.isFinished && it.fraction > BEGUN }, ahead)

    // The one touched last. Several can have the same time, when they were ticked or synced
    // together: then it's the furthest.
    fun List<E>.latest(): Int? = indices.filter { position(this[it]) != null }
        .maxWithOrNull(compareBy({ position(this[it])!!.updatedAtMillis }, { it }))

    val all = episodes.sortedWith(compareBy(seasonOf, numberOf))
    all.latest()?.let { all[it] }?.takeIf { position(it)?.isFinished == false }?.let { return offer(it, ahead = true) }

    // Season 0 is where the specials go. A show doesn't begin with those, nor carry on with them.
    val story = all.filter { seasonOf(it) != 0 }.ifEmpty { all }
    // Some providers list an episode once for each quality. Having seen one is having seen them all.
    val seen = story.filter { numberOf(it) > 0 && position(it)?.isFinished == true }
        .mapTo(HashSet()) { seasonOf(it) to numberOf(it) }
    fun unseen(episode: E) =
        position(episode)?.isFinished != true && (seasonOf(episode) to numberOf(episode)) !in seen

    val at = story.latest() ?: return story.firstOrNull()?.let { offer(it, ahead = false) }
    val last = story[at]
    // One they left part-way is still to be seen: they had a special in between.
    val ahead = story.drop(if (position(last)!!.isFinished) at + 1 else at)
    ahead.firstOrNull(::unseen)?.let { return offer(it, ahead = true) }
    story.firstOrNull(::unseen)?.let { return offer(it, ahead = false) }

    // They have seen all of it. If they have played one again, they go on from there.
    val again = ahead.takeUnless { position(last)!!.isTick }?.firstOrNull {
        numberOf(it) <= 0 || seasonOf(it) != seasonOf(last) || numberOf(it) != numberOf(last)
    }
    return offer(again ?: story.first(), ahead = again != null)
}

/**
 * What comes after [last], the episode of a show that was watched last, and to its end. Null when nothing
 * does: this neither goes back to one that was passed over, as [nextUp] does, nor to the beginning.
 *
 * After a special that is the next special, unless the viewer is in the middle of the story.
 */
internal fun <E> nextAfter(
    last: E,
    episodes: List<E>,
    positions: Map<String, PlaybackPosition>,
    keyOf: (E) -> String,
    seasonOf: (E) -> Int,
    numberOf: (E) -> Int,
): NextUp<E>? {
    fun among(some: List<E>) = nextUp(some, positions, keyOf, seasonOf, numberOf)?.takeIf { it.ahead }
    return among(episodes) ?: if (seasonOf(last) == 0) among(episodes.filter { seasonOf(it) == 0 }) else null
}

/** How many of [episodes], which are all of one season, have been watched, and how many there are. */
internal fun <E> watchedOf(
    episodes: List<E>,
    positions: Map<String, PlaybackPosition>,
    keyOf: (E) -> String,
    numberOf: (E) -> Int,
): Pair<Int, Int> {
    // Here too, one that is listed in several qualities is one episode.
    val copies = episodes.groupBy { episode -> numberOf(episode).takeIf { it > 0 } ?: keyOf(episode) }.values
    return copies.count { it.any { copy -> positions[keyOf(copy)]?.isFinished == true } } to copies.size
}

/** Less than this counts as opened by mistake. The page draws no line for it either. */
private const val BEGUN = 0.01f
