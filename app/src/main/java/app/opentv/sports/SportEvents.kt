/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import androidx.compose.runtime.Immutable
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import app.opentv.data.repo.distinctByQuality
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One sport programme on one guide channel, at the times the viewer's guide corrections give it.
 *
 * @property about how its description begins, where the title doesn't say who plays.
 */
internal class SportAiring(
    val guideId: String,
    val startMillis: Long,
    val endMillis: Long,
    val title: String,
    val about: String?,
    val sighting: Sighting,
)

/** A channel that shows an event, with every copy of it the providers have, the one that plays first. */
@Immutable
data class SportShowing(
    val copies: List<Channel>,
    /** The guide this channel goes by. */
    val guideId: String,
    val startMillis: Long,
    val endMillis: Long,
    private val rawName: Boolean = false,
) {
    val channel: Channel get() = copies.first()
    val name: String get() = channel.shownName(rawName)
    val logoUrl: String? get() = channel.logoUrl ?: copies.firstNotNullOfOrNull { it.logoUrl }

    fun isOnAt(nowMillis: Long): Boolean = nowMillis in startMillis until endMillis
}

/** One event, however many channels show it. */
@Immutable
data class SportEvent(
    /** Its own for as long as the guide has the event, so that a list can find its place again. */
    val key: String,
    val title: String,
    val about: String?,
    val sport: Sport,
    /** Highlights, a repeat or a magazine. */
    val repeat: Boolean,
    /** Never empty. Favourites first, then as in Live TV. */
    val showings: List<SportShowing>,
) {
    val startMillis: Long = showings.minOf { it.startMillis }
    val endMillis: Long = showings.maxOf { it.endMillis }

    fun isOnAt(nowMillis: Long): Boolean = showings.any { it.isOnAt(nowMillis) }

    /** The channels it isn't over on: those that have it on now, then those that will. */
    fun showingsFrom(nowMillis: Long): List<SportShowing> {
        val (onNow, later) = showings.filter { it.endMillis > nowMillis }.partition { it.isOnAt(nowMillis) }
        return onNow + later
    }

    /** The event on the channels that [open] lets through, or null if there are none. */
    internal fun on(open: (Channel) -> Boolean): SportEvent? {
        val left = showings.mapNotNull { showing ->
            val copies = showing.copies.filter(open)
            if (copies.isEmpty()) null else if (copies.size == showing.copies.size) showing else showing.copy(copies = copies)
        }
        return if (left.isEmpty()) null else copy(showings = left)
    }
}

/** A stretch of the Sports page: what is on now, or the rest of a day. */
@Immutable
data class SportSection(
    val kind: Kind,
    val day: LocalDate,
    val events: List<SportEvent>,
    /** What isn't the event itself, which goes below. */
    val repeats: List<SportEvent>,
) {
    enum class Kind { ON_NOW, LATER_TODAY, TOMORROW, DAY }
}

/** [events] as the page has them at [nowMillis], a day being a day where the viewer is. */
fun sportSections(events: List<SportEvent>, nowMillis: Long, zone: ZoneId): List<SportSection> {
    fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    fun section(kind: SportSection.Kind, day: LocalDate, of: List<SportEvent>): SportSection {
        val (repeats, live) = of.partition { it.repeat }
        return SportSection(kind, day, live, repeats)
    }

    val today = dayOf(nowMillis)
    val (onNow, others) = events.filter { it.endMillis > nowMillis }.partition { it.isOnAt(nowMillis) }
    return buildList {
        // What has just begun is what people come for; what has been on all day can wait at the end.
        if (onNow.isNotEmpty()) add(section(SportSection.Kind.ON_NOW, today, onNow.sortedByDescending { it.startMillis }))
        // An event can have ended on one channel and not begun on the next: it counts from there.
        fun nextStart(event: SportEvent): Long =
            event.showings.filter { it.startMillis > nowMillis }.minOfOrNull { it.startMillis } ?: event.startMillis
        others.sortedWith(compareBy(::nextStart, SportEvent::title)).groupBy { dayOf(nextStart(it)) }.forEach { (day, onDay) ->
            val kind = when (day) {
                today -> SportSection.Kind.LATER_TODAY
                today.plusDays(1) -> SportSection.Kind.TOMORROW
                else -> SportSection.Kind.DAY
            }
            add(section(kind, day, onDay))
        }
    }
}

/** The copies of one channel and the guide they go by. */
internal class Carrier(val copies: List<Channel>, val guideId: String)

/**
 * [channels] by the guide each goes by. Where copies of a channel make one row in Live TV they make one
 * here, and the row's guide is found the way Live TV finds it: the first id that has any programmes.
 */
internal fun carriersOf(channels: List<Channel>, withProgrammes: Set<String>, merged: Boolean): Map<String, List<Carrier>> {
    val inOrder = channels.sortedWith(compareBy({ it.sortIndex }, { it.displayName }))
    val rows = if (merged) {
        inOrder.groupBy(::copyKey).values.map { copies -> distinctByQuality(copies.sortedByDescending { it.qualityRank }) }
    } else {
        inOrder.map(::listOf)
    }
    return rows.mapNotNull { copies ->
        copies.flatMap { it.epgCandidates }.firstOrNull { it in withProgrammes }?.let { guideId -> Carrier(copies, guideId) }
    }.groupBy { it.guideId }
}

/** What the copies of a channel have in common. A channel without a key is only a copy of itself. */
private fun copyKey(channel: Channel): String = channel.groupKey.ifEmpty { "#${channel.id}" }

/**
 * Makes one event of the airings that are the same one, on every channel that shows it.
 *
 * Two airings are the same event when they name the same two sides within the hour (one channel begins
 * with the build-up, the next with the whistle), or have the same title and begin together. "Live
 * Football" says too little for that: there the descriptions have to agree as well.
 */
internal fun sportEvents(airings: List<SportAiring>, carriers: Map<String, List<Carrier>>, rawNames: Boolean): List<SportEvent> {
    class Cluster(val first: SportAiring) {
        val members = arrayListOf(first)
        var sport = first.sighting.sport

        fun takes(airing: SportAiring): Boolean {
            // One channel showing the same thing twice is showing it twice.
            if (members.any { it.guideId == airing.guideId } || members.none { it.endMillis > airing.startMillis }) return false
            val other = airing.sighting.sport
            if (sport != other && sport != Sport.OTHER && other != Sport.OTHER) return false
            val apart = airing.startMillis - first.startMillis
            return when (first.sighting.precision) {
                Precision.SIDES -> apart < SAME_MATCH_MILLIS
                Precision.NAMED -> apart < SAME_START_MILLIS
                Precision.VAGUE -> apart < SAME_START_MILLIS && airing.about != null && members.any { it.about == airing.about }
            }
        }

        fun add(airing: SportAiring) {
            members += airing
            if (sport == Sport.OTHER) sport = airing.sighting.sport
        }
    }

    val clusters = ArrayList<Cluster>()
    airings.filter { it.guideId in carriers }
        .groupBy { Triple(it.sighting.subject, it.sighting.repeat, it.sighting.precision) }.values
        .forEach { alike ->
            val open = ArrayList<Cluster>()
            for (airing in alike.sortedWith(compareBy({ it.startMillis }, { it.guideId }))) {
                open.removeAll { airing.startMillis - it.first.startMillis >= SAME_MATCH_MILLIS }
                val same = open.firstOrNull { it.takes(airing) }
                if (same != null) same.add(airing) else Cluster(airing).also { open += it; clusters += it }
            }
        }

    return clusters.map { cluster ->
        val showings = cluster.members.flatMap { airing ->
            carriers.getValue(airing.guideId).map { carrier ->
                airing to SportShowing(carrier.copies, carrier.guideId, airing.startMillis, airing.endMillis, rawNames)
            }
        }.sortedWith(
            compareByDescending<Pair<SportAiring, SportShowing>> { (_, showing) -> showing.copies.any { it.favourite } }
                // Where the first of its copies stands, as in Live TV.
                .thenBy { (_, showing) -> showing.copies.minOf { it.sortIndex } }
                .thenBy { (_, showing) -> showing.name },
        )
        val airing = showings.first().first
        val about = airing.about ?: cluster.members.firstNotNullOfOrNull { it.about }
        SportEvent(
            key = "${cluster.first.guideId}@${cluster.first.startMillis}",
            title = airing.title,
            about = about,
            sport = if (cluster.sport == Sport.OTHER) about?.let(SportsDetector::sportIn) ?: Sport.OTHER else cluster.sport,
            repeat = airing.sighting.repeat,
            showings = showings.map { it.second },
        )
    }
}

private const val SAME_START_MILLIS = 15 * 60_000L

/** An hour exactly is a "+1" channel, which shows it for those who missed the start. */
private const val SAME_MATCH_MILLIS = 60 * 60_000L
