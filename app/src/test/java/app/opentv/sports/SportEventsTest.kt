/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import app.opentv.data.model.Channel
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Test

/** Many airings, one event; and which day it belongs to. */
class SportEventsTest {

    private val london = ZoneId.of("Europe/London")

    private fun at(text: String, zone: ZoneId = london): Long =
        LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun channel(
        id: Long,
        name: String,
        guide: String? = "guide$id",
        key: String = name.lowercase().filter { it in 'a'..'z' || it.isDigit() },
        rank: Int = 0,
        quality: String = "",
        favourite: Boolean = false,
        sort: Int = id.toInt(),
    ) = Channel(
        id = id, sourceId = 1, streamId = "$id", name = "UK| $name $quality".trim(), displayName = name, groupKey = key, qualityRank = rank,
        qualityLabel = quality, categoryId = "1", logoUrl = null, epgChannelId = guide, number = null, streamUrl = "http://localhost/$id",
        favourite = favourite, sortIndex = sort,
    )

    private fun airing(guide: String, title: String, start: String, end: String, about: String? = null) =
        SportAiring(guide, at(start), at(end), title, about, SportsDetector.spot("Sport", title)!!)

    private fun events(channels: List<Channel>, vararg airings: SportAiring, merged: Boolean = true): List<SportEvent> {
        val carriers = carriersOf(channels, airings.mapTo(HashSet()) { it.guideId }, merged)
        return sportEvents(airings.toList(), carriers, rawNames = !merged)
    }

    private val one = channel(1, "Harbour Sport")
    private val two = channel(2, "Bay Sport")
    private val three = channel(3, "Coast Sport")

    // ---- One event, many channels ----------------------------------------------------------------

    @Test
    fun `the same match on three channels is one event`() {
        val events = events(
            listOf(one, two, three),
            airing("guide1", "Live Football: Northport v Southbay", "2026-12-23T19:30", "2026-12-23T22:00"),
            airing("guide2", "Premier League: Southbay vs Northport", "2026-12-23T20:00", "2026-12-23T22:00"),
            airing("guide3", "Northport - Southbay", "2026-12-23T19:55", "2026-12-23T22:15"),
        )
        assertThat(events).hasSize(1)
        assertThat(events[0].showings.map { it.name }).containsExactly("Harbour Sport", "Bay Sport", "Coast Sport").inOrder()
        assertThat(events[0].sport).isEqualTo(Sport.FOOTBALL)
        assertThat(events[0].startMillis).isEqualTo(at("2026-12-23T19:30"))
        assertThat(events[0].endMillis).isEqualTo(at("2026-12-23T22:15"))
    }

    @Test
    fun `a favourite channel is the one that is offered first`() {
        val events = events(
            listOf(one, two.copy(favourite = true)),
            airing("guide1", "Northport v Southbay", "2026-12-23T20:00", "2026-12-23T22:00"),
            airing("guide2", "Live: Northport v Southbay", "2026-12-23T20:00", "2026-12-23T22:00"),
        )
        assertThat(events.single().showings.map { it.name }).containsExactly("Bay Sport", "Harbour Sport").inOrder()
        assertThat(events.single().title).isEqualTo("Live: Northport v Southbay")
    }

    @Test
    fun `the same sides later or in another sport are another event`() {
        assertThat(
            events(
                listOf(one, two),
                airing("guide1", "Northport v Southbay", "2026-12-23T12:00", "2026-12-23T14:00"),
                airing("guide2", "Northport v Southbay", "2026-12-23T13:00", "2026-12-23T15:00"),
            ),
        ).hasSize(2)
        assertThat(
            events(
                listOf(one, two),
                airing("guide1", "Football: Northport v Southbay", "2026-12-23T12:00", "2026-12-23T14:00"),
                airing("guide2", "Handball: Northport v Southbay", "2026-12-23T12:00", "2026-12-23T14:00"),
            ),
        ).hasSize(2)
    }

    @Test
    fun `highlights are never one with the match`() {
        val events = events(
            listOf(one, two),
            airing("guide1", "Northport v Southbay", "2026-12-23T20:00", "2026-12-23T22:00"),
            airing("guide2", "Highlights: Northport v Southbay", "2026-12-23T20:30", "2026-12-23T21:00"),
        )
        assertThat(events.map { it.repeat }).containsExactly(false, true)
    }

    @Test
    fun `a channel that shows it twice in a row shows it twice`() {
        assertThat(
            events(
                listOf(one),
                airing("guide1", "Sports Desk", "2026-12-23T12:00", "2026-12-23T12:10"),
                airing("guide1", "Sports Desk", "2026-12-23T12:10", "2026-12-23T12:20"),
            ),
        ).hasSize(2)
    }

    @Test
    fun `a title of its own makes one event where the channels begin together`() {
        val grandPrix = "Formula 1: Monaco Grand Prix"
        assertThat(
            events(
                listOf(one, two, three),
                airing("guide1", grandPrix, "2026-12-23T14:00", "2026-12-23T16:00", about = "Seventy-eight laps of the harbour."),
                airing("guide2", grandPrix, "2026-12-23T14:10", "2026-12-23T16:00", about = "The race."),
                airing("guide3", grandPrix, "2026-12-23T14:30", "2026-12-23T16:00"),
            ).map { it.showings.size },
        ).containsExactly(2, 1)
    }

    @Test
    fun `live football on two channels is two matches unless the descriptions agree`() {
        val title = "Live Football"
        fun merged(first: String?, second: String?) = events(
            listOf(one, two),
            airing("guide1", title, "2026-12-23T20:00", "2026-12-23T22:00", about = first),
            airing("guide2", title, "2026-12-23T20:00", "2026-12-23T22:00", about = second),
        ).size == 1
        assertThat(merged(null, null)).isFalse()
        assertThat(merged("From the Harbour Stadium.", "From the Bay Ground.")).isFalse()
        assertThat(merged("From the Harbour Stadium.", null)).isFalse()
        assertThat(merged("From the Harbour Stadium.", "From the Harbour Stadium.")).isTrue()
    }

    @Test
    fun `the description names the sport where neither title nor category does`() {
        val event = events(
            listOf(one),
            airing("guide1", "Super Sunday Extra", "2026-12-23T20:00", "2026-12-23T22:00", about = "Premier League action from the coast."),
        ).single()
        assertThat(event.sport).isEqualTo(Sport.FOOTBALL)
        assertThat(event.about).isEqualTo("Premier League action from the coast.")
    }

    // ---- The copies of a channel --------------------------------------------------------------------

    @Test
    fun `copies of a channel are one channel as in Live TV`() {
        val hd = channel(1, "Harbour Sport", guide = "harbour", rank = 200, quality = "HD")
        val uhd = channel(2, "Harbour Sport", guide = null, rank = 400, quality = "4K")
        val again = channel(3, "Harbour Sport", guide = "harbour", rank = 200, quality = "HD")
        val match = airing("harbour", "Northport v Southbay", "2026-12-23T20:00", "2026-12-23T22:00")

        val merged = events(listOf(hd, uhd, again), match).single()
        assertThat(merged.showings.single().copies.map { it.id }).containsExactly(2L, 1L).inOrder()

        val apart = events(listOf(hd, uhd, again), match, merged = false).single()
        assertThat(apart.showings.map { it.channel.id }).containsExactly(1L, 3L)
        assertThat(apart.showings.map { it.name }).containsExactly("UK| Harbour Sport HD", "UK| Harbour Sport HD")
    }

    @Test
    fun `a channel goes by the first of its guides that has anything`() {
        val channel = channel(1, "Harbour Sport", guide = "provider").copy(matchedEpgId = "matched")
        val onMatched = airing("matched", "Northport v Southbay", "2026-12-23T20:00", "2026-12-23T22:00")
        fun carrier(withProgrammes: Set<String>) = carriersOf(listOf(channel), withProgrammes, merged = true).keys
        assertThat(carrier(setOf("matched"))).containsExactly("matched")
        assertThat(carrier(setOf("provider", "matched"))).containsExactly("provider")
        assertThat(carrier(emptySet())).isEmpty()
        assertThat(events(listOf(channel), onMatched)).hasSize(1)
    }

    @Test
    fun `channels whose names give no key are not copies of each other`() {
        val nameless = listOf(channel(1, "★", guide = "a", key = ""), channel(2, "☆", guide = "a", key = ""))
        val match = airing("a", "Northport v Southbay", "2026-12-23T20:00", "2026-12-23T22:00")
        assertThat(events(nameless, match).single().showings.map { it.channel.id }).containsExactly(1L, 2L)
    }

    // ---- Days ---------------------------------------------------------------------------------------

    private fun event(start: String, end: String, zone: ZoneId = london, title: String = "Northport v Southbay", repeat: Boolean = false) =
        SportEvent(
            key = title + start, title = title, about = null, sport = Sport.FOOTBALL, repeat = repeat,
            showings = listOf(SportShowing(listOf(one), "guide1", at(start, zone), at(end, zone))),
        )

    private fun shape(sections: List<SportSection>) = sections.map { "${it.kind} ${it.day}: ${(it.events + it.repeats).size}" }

    @Test
    fun `the page goes from now to later today to tomorrow to the days after`() {
        val now = at("2026-12-23T20:30")
        val sections = sportSections(
            listOf(
                event("2026-12-23T18:00", "2026-12-23T20:00"),
                event("2026-12-23T20:00", "2026-12-23T22:00"),
                event("2026-12-23T23:30", "2026-12-24T01:30"),
                event("2026-12-24T00:15", "2026-12-24T02:00"),
                event("2026-12-24T20:00", "2026-12-24T22:00"),
                event("2026-12-26T12:30", "2026-12-26T14:30"),
            ),
            now, london,
        )
        assertThat(shape(sections)).containsExactly(
            "ON_NOW 2026-12-23: 1", "LATER_TODAY 2026-12-23: 1", "TOMORROW 2026-12-24: 2", "DAY 2026-12-26: 1",
        ).inOrder()
    }

    @Test
    fun `what runs past midnight stays on now and the day turns under the rest`() {
        val events = listOf(
            event("2026-12-23T23:30", "2026-12-24T01:30"),
            event("2026-12-24T02:00", "2026-12-24T04:00"),
            event("2026-12-25T00:00", "2026-12-25T02:00"),
        )
        assertThat(shape(sportSections(events, at("2026-12-23T23:59"), london))).containsExactly(
            "ON_NOW 2026-12-23: 1", "TOMORROW 2026-12-24: 1", "DAY 2026-12-25: 1",
        ).inOrder()
        assertThat(shape(sportSections(events, at("2026-12-24T00:00"), london))).containsExactly(
            "ON_NOW 2026-12-24: 1", "LATER_TODAY 2026-12-24: 1", "TOMORROW 2026-12-25: 1",
        ).inOrder()
    }

    @Test
    fun `a day is a day where the viewer is`() {
        // Half past eight in the evening in New York is the next day in Berlin and Auckland.
        val newYork = ZoneId.of("America/New_York")
        val events = listOf(event("2026-12-23T20:30", "2026-12-23T23:00", newYork))
        val now = at("2026-12-23T12:00", newYork)
        assertThat(sportSections(events, now, newYork).single().kind).isEqualTo(SportSection.Kind.LATER_TODAY)
        assertThat(sportSections(events, now, ZoneId.of("Europe/Berlin")).single().kind).isEqualTo(SportSection.Kind.TOMORROW)
        assertThat(sportSections(events, now, ZoneId.of("Pacific/Auckland")).single().kind).isEqualTo(SportSection.Kind.LATER_TODAY)
    }

    @Test
    fun `the days either side of a clock change are whole days`() {
        // The clocks go forward in the small hours of 28 March 2027 and back on 31 October.
        for ((day, before) in listOf("2027-03-28" to "2027-03-27", "2027-10-31" to "2027-10-30")) {
            val sections = sportSections(
                listOf(event("${day}T00:30", "${day}T00:50"), event("${day}T23:30", "${day}T23:50")),
                at("${before}T23:45"), london,
            )
            assertThat(shape(sections)).containsExactly("TOMORROW $day: 2")
        }
    }

    @Test
    fun `highlights go below the events and what just began goes above what has been on for hours`() {
        val now = at("2026-12-23T20:30")
        val section = sportSections(
            listOf(
                event("2026-12-23T06:00", "2026-12-23T23:00", title = "Sports Desk"),
                event("2026-12-23T20:25", "2026-12-23T21:00", title = "Highlights", repeat = true),
                event("2026-12-23T20:15", "2026-12-23T22:00", title = "The Late Match"),
            ),
            now, london,
        ).single()
        assertThat(section.events.map { it.title }).containsExactly("The Late Match", "Sports Desk").inOrder()
        assertThat(section.repeats.map { it.title }).containsExactly("Highlights")
        assertThat(section.day).isEqualTo(LocalDate.of(2026, 12, 23))
    }

    @Test
    fun `an event between two channels counts from its next start`() {
        val event = SportEvent(
            key = "a", title = "Northport v Southbay", about = null, sport = Sport.FOOTBALL, repeat = false,
            showings = listOf(
                SportShowing(listOf(one), "guide1", at("2026-12-23T19:00"), at("2026-12-23T19:10")),
                SportShowing(listOf(two), "guide2", at("2026-12-23T19:30"), at("2026-12-23T21:00")),
            ),
        )
        assertThat(sportSections(listOf(event), at("2026-12-23T19:05"), london).single().kind).isEqualTo(SportSection.Kind.ON_NOW)
        assertThat(sportSections(listOf(event), at("2026-12-23T19:20"), london).single().kind).isEqualTo(SportSection.Kind.LATER_TODAY)
        assertThat(sportSections(listOf(event), at("2026-12-23T21:00"), london)).isEmpty()
    }
}
