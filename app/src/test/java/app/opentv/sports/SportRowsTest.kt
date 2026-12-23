/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import app.opentv.data.model.Channel
import app.opentv.ui.sports.SportsList
import app.opentv.ui.sports.playerQueue
import app.opentv.ui.sports.sportsList
import com.google.common.truth.Truth.assertThat
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Test

/** The Sports page line by line, and what the player gets of it. */
class SportRowsTest {
    private val london = ZoneId.of("Europe/London")
    private val now = at("2026-12-23T20:00")

    private fun at(text: String): Long = LocalDateTime.parse(text).atZone(london).toInstant().toEpochMilli()

    private fun showing(channel: Long, start: String, end: String) = SportShowing(
        copies = listOf(
            Channel(
                id = channel, sourceId = 1, streamId = "$channel", name = "Arena $channel", categoryId = "s", logoUrl = null,
                epgChannelId = "g$channel", number = channel.toInt(), streamUrl = "http://localhost/$channel",
            ),
        ),
        guideId = "g$channel",
        startMillis = at("2026-12-$start"),
        endMillis = at("2026-12-$end"),
    )

    private fun event(title: String, sport: Sport, vararg showings: SportShowing, repeat: Boolean = false) =
        SportEvent(key = title, title = title, about = null, sport = sport, repeat = repeat, showings = showings.toList())

    private val match = event("Northport v Southbay", Sport.FOOTBALL, showing(1, "23T19:45", "23T22:00"), showing(2, "23T19:30", "23T22:15"))
    private val tennis = event("Shoreline Open", Sport.TENNIS, showing(3, "23T14:00", "23T21:00"))
    private val goals = event("Goals of the Week", Sport.FOOTBALL, showing(4, "23T19:50", "23T20:30"), repeat = true)
    private val late = event("Late Bout", Sport.COMBAT, showing(3, "23T22:00", "23T23:30"))
    private val replay = event("Gulls v Terns (R)", Sport.BASKETBALL, showing(5, "24T10:00", "24T12:00"), repeat = true)
    private val over = event("Morning Golf", Sport.GOLF, showing(6, "23T08:00", "23T12:00"))
    private val all = listOf(over, late, goals, replay, tennis, match)

    private fun list(sport: Sport? = null, atMillis: Long = now): SportsList = sportsList(all, sport, atMillis, london)

    private fun SportsList.lines(): List<String> = rows.map { row ->
        listOfNotNull(row.section?.name, "repeats".takeIf { row.startsRepeats }, row.event.title).joinToString(" / ")
    }

    @Test
    fun `every part has its heading on its first line, and its repeats have theirs`() {
        assertThat(list().lines()).containsExactly(
            "ON_NOW / Northport v Southbay",
            "Shoreline Open",
            "repeats / Goals of the Week",
            "LATER_TODAY / Late Bout",
            "TOMORROW / repeats / Gulls v Terns (R)",
        ).inOrder()
        assertThat(list().rows.map { it.hasHeading }).containsExactly(true, false, true, true, true).inOrder()
    }

    @Test
    fun `there is a choice of the sports that are still to be seen, in their usual order`() {
        assertThat(list().sports)
            .containsExactlyElementsIn(listOf(Sport.FOOTBALL, Sport.TENNIS, Sport.BASKETBALL, Sport.COMBAT).sorted()).inOrder()
        assertThat(list().sport).isNull()
    }

    @Test
    fun `one sport alone, and everything again when its last event is over`() {
        val football = list(Sport.FOOTBALL)
        assertThat(football.lines()).containsExactly("ON_NOW / Northport v Southbay", "repeats / Goals of the Week").inOrder()
        assertThat(football.sports).isEqualTo(list().sports)

        val later = list(Sport.FOOTBALL, atMillis = at("2026-12-23T22:15"))
        assertThat(later.sport).isNull()
        assertThat(later.lines()).containsExactly("ON_NOW / Late Bout", "TOMORROW / repeats / Gulls v Terns (R)").inOrder()
    }

    @Test
    fun `nothing left makes an empty page`() {
        val list = list(atMillis = at("2026-12-25T00:00"))
        assertThat(list.rows).isEmpty()
        assertThat(list.sports).isEmpty()
    }

    // ---- What the player steps through -----------------------------------------------------------

    @Test
    fun `the player gets each event on now once, on the channel that was picked`() {
        val onNow = listOf(match, tennis, goals)
        fun queue(of: SportShowing) = playerQueue(onNow, of.channel, now).map { it.name }
        assertThat(queue(tennis.showings[0])).containsExactly("Arena 1", "Arena 3", "Arena 4").inOrder()
        assertThat(queue(match.showings[1])).containsExactly("Arena 2", "Arena 3", "Arena 4").inOrder()
    }

    @Test
    fun `an event that is over on one channel is stepped to on the next`() {
        val split = event("Marathon", Sport.ATHLETICS, showing(7, "23T17:00", "23T19:55"), showing(8, "23T19:50", "23T22:00"))
        assertThat(playerQueue(listOf(split, tennis), tennis.showings[0].channel, now).map { it.name })
            .containsExactly("Arena 8", "Arena 3").inOrder()
    }

    @Test
    fun `a list that leads nowhere is none, and the player makes its own`() {
        assertThat(playerQueue(listOf(tennis), tennis.showings[0].channel, now)).isEmpty()
        assertThat(playerQueue(emptyList(), tennis.showings[0].channel, now)).isEmpty()
        // Opened from the programme dialog for something that isn't on yet.
        assertThat(playerQueue(listOf(match, tennis), replay.showings[0].channel, now)).isEmpty()
    }
}
