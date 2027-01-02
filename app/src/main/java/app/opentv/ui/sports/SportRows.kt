/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.sports

import app.opentv.data.antenna.isAntenna
import androidx.compose.runtime.Immutable
import app.opentv.data.model.Channel
import app.opentv.player.PlaybackQueue
import app.opentv.sports.Sport
import app.opentv.sports.SportEvent
import app.opentv.sports.SportSection
import app.opentv.sports.sportSections
import java.time.LocalDate
import java.time.ZoneId

/**
 * One line of the Sports page.
 *
 * @property section what it is the first line of, if of anything.
 * @property startsRepeats whether the highlights and repeats of its section begin here.
 */
@Immutable
internal data class SportRow(
    val event: SportEvent,
    val section: SportSection.Kind?,
    val day: LocalDate,
    val startsRepeats: Boolean,
) {
    val hasHeading: Boolean get() = section != null || startsRepeats
}

/**
 * The Sports page from top to bottom.
 *
 * @property sports what there is, to narrow the page down to.
 * @property sport what it is narrowed down to, or null for everything.
 */
@Immutable
internal class SportsList(val sports: List<Sport>, val sport: Sport?, val rows: List<SportRow>)

internal fun sportsList(events: List<SportEvent>, sport: Sport?, nowMillis: Long, zone: ZoneId): SportsList {
    val ahead = events.filter { it.endMillis > nowMillis }
    val sports = ahead.mapTo(HashSet()) { it.sport }.sorted()
    // The last event of the chosen sport may have ended.
    val chosen = sport?.takeIf { it in sports }
    val sections = sportSections(if (chosen == null) ahead else ahead.filter { it.sport == chosen }, nowMillis, zone)
    val rows = sections.flatMap { section ->
        (section.events + section.repeats).mapIndexed { index, event ->
            SportRow(
                event = event,
                section = section.kind.takeIf { index == 0 },
                day = section.day,
                startsRepeats = index == section.events.size,
            )
        }
    }
    return SportsList(sports, chosen, rows)
}

/**
 * What the player steps through once [channel] has been opened from the page: every event that is
 * [onNow], on the channel that comes first. Empty if that leads nowhere; the player then finds itself
 * the provider's own list.
 */
internal fun playerQueue(onNow: List<SportEvent>, channel: Channel, nowMillis: Long): List<PlaybackQueue.Item> {
    val items = onNow.mapNotNull { event ->
        val showings = event.showingsFrom(nowMillis)
        val showing = showings.firstOrNull { it.channel.id == channel.id } ?: showings.firstOrNull()
        showing?.let { PlaybackQueue.Item(it.channel.id, it.name, it.logoUrl, it.channel.channelNumber, it.channel.isAntenna) }
    }.distinctBy { it.id }
    return if (items.size > 1 && items.any { it.id == channel.id }) items else emptyList()
}
