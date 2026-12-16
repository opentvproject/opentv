/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Programme
import app.opentv.data.model.SeriesRule
import app.opentv.recording.RecurringRules
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

class RecurringRulesTest {

    private val london = ZoneId.of("Europe/London")

    private fun at(text: String, zone: ZoneId = london): Long =
        LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun programme(title: String, start: String = "2026-03-02T18:00", minutes: Long = 30) =
        Programme(feedId = 1, epgChannelId = "bbc1", startUtcMillis = at(start), endUtcMillis = at(start) + minutes * 60_000, title = title)

    private fun titleRule(title: String) =
        SeriesRule(channelId = 1, channelName = "BBC One", titleKey = RecurringRules.titleKey(title), title = title)

    private fun slotRule(startMinute: Int, minutes: Int, days: Int) = SeriesRule(
        channelId = 1, channelName = "BBC One", titleKey = "", title = "News",
        slotStartMinute = startMinute, slotDurationMinutes = minutes, slotDays = days,
    )

    @Test
    fun `a series link matches its title however the guide decorates it`() {
        val rule = titleRule("Countryfile")
        assertThat(RecurringRules.matchesTitle(rule, programme("Countryfile"))).isTrue()
        assertThat(RecurringRules.matchesTitle(rule, programme("COUNTRYFILE"))).isTrue()
        assertThat(RecurringRules.matchesTitle(rule, programme("New: Countryfile"))).isTrue()
        assertThat(RecurringRules.matchesTitle(rule, programme("Countryfile (R)"))).isTrue()
        assertThat(RecurringRules.matchesTitle(rule, programme("Countryfile Diaries"))).isFalse()
        assertThat(RecurringRules.matchesTitle(rule, programme("Escape to the Country"))).isFalse()
    }

    @Test
    fun `a link made from a decorated title still matches the plain one`() {
        val rule = titleRule("New: Countryfile")
        assertThat(RecurringRules.matchesTitle(rule, programme("Countryfile"))).isTrue()
    }

    @Test
    fun `a rule made before the decoration was ignored keeps matching what it used to`() {
        val legacy = SeriesRule(channelId = 1, channelName = "BBC One", titleKey = "newcountryfile", title = "New: Countryfile")
        assertThat(RecurringRules.matchesTitle(legacy, programme("New: Countryfile"))).isTrue()
    }

    @Test
    fun `titles in other scripts are keys of their own, not empty ones that match everything`() {
        val rule = titleRule("Новости")
        assertThat(rule.titleKey).isNotEmpty()
        assertThat(RecurringRules.matchesTitle(rule, programme("Новости"))).isTrue()
        assertThat(RecurringRules.matchesTitle(rule, programme("Время"))).isFalse()
        // An old rule left with an empty key matches nothing rather than everything.
        val broken = SeriesRule(channelId = 1, channelName = "Первый", titleKey = "", title = "Новости")
        assertThat(RecurringRules.matchesTitle(broken, programme("Время"))).isFalse()
    }

    @Test
    fun `a slot rule matches no titles`() {
        val rule = slotRule(18 * 60, 30, RecurringRules.EVERY_DAY).copy(titleKey = "news")
        assertThat(RecurringRules.matchesTitle(rule, programme("News"))).isFalse()
    }

    @Test
    fun `a daily slot falls every day at the same local time`() {
        val rule = slotRule(18 * 60, 30, RecurringRules.EVERY_DAY)
        val slots = RecurringRules.occurrences(rule, at("2026-03-02T12:00"), at("2026-03-05T12:00"), london)
        assertThat(slots.map { it.startMillis }).containsExactly(
            at("2026-03-02T18:00"), at("2026-03-03T18:00"), at("2026-03-04T18:00"),
        ).inOrder()
        slots.forEach { assertThat(it.endMillis - it.startMillis).isEqualTo(30 * 60_000L) }
    }

    @Test
    fun `a slot already under way is included`() {
        val rule = slotRule(23 * 60 + 30, 60, RecurringRules.EVERY_DAY)
        val slots = RecurringRules.occurrences(rule, at("2026-03-03T00:10"), at("2026-03-03T12:00"), london)
        assertThat(slots.map { it.startMillis }).containsExactly(at("2026-03-02T23:30"))
    }

    @Test
    fun `a weekly slot only falls on its day`() {
        val monday = RecurringRules.dayBit(DayOfWeek.MONDAY)
        val rule = slotRule(20 * 60, 60, monday)
        val slots = RecurringRules.occurrences(rule, at("2026-03-01T00:00"), at("2026-03-15T00:00"), london)
        assertThat(slots.map { it.startMillis }).containsExactly(at("2026-03-02T20:00"), at("2026-03-09T20:00")).inOrder()
    }

    @Test
    fun `the slot keeps its wall-clock time across the clock change`() {
        // The UK clocks go forward on 29 March 2026.
        val rule = slotRule(18 * 60, 30, RecurringRules.EVERY_DAY)
        val slots = RecurringRules.occurrences(rule, at("2026-03-28T12:00"), at("2026-03-30T12:00"), london)
        assertThat(slots.map { it.startMillis }).containsExactly(at("2026-03-28T18:00"), at("2026-03-29T18:00")).inOrder()
        assertThat(slots[1].startMillis - slots[0].startMillis).isEqualTo(23 * 60 * 60_000L)
    }

    @Test
    fun `a broken slot rule books nothing`() {
        assertThat(RecurringRules.occurrences(slotRule(18 * 60, 0, RecurringRules.EVERY_DAY), 0, Long.MAX_VALUE / 2, london)).isEmpty()
        assertThat(RecurringRules.occurrences(slotRule(18 * 60, 30, 0), 0, 10_000_000_000, london)).isEmpty()
        assertThat(RecurringRules.occurrences(titleRule("News"), 0, 10_000_000_000, london)).isEmpty()
    }

    @Test
    fun `the slot for a programme is its local start and length`() {
        val p = programme("News", start = "2026-03-04T18:00", minutes = 45)
        val daily = RecurringRules.slotFor(p, london, weekly = false)
        assertThat(daily).isEqualTo(RecurringRules.Slot(18 * 60, 45, RecurringRules.EVERY_DAY))
        val weekly = RecurringRules.slotFor(p, london, weekly = true)
        assertThat(weekly.days).isEqualTo(RecurringRules.dayBit(DayOfWeek.WEDNESDAY))
    }

    @Test
    fun `a slot is named after what the guide has on at its start`() {
        val list = listOf(programme("Quiz", "2026-03-02T17:30"), programme("News", "2026-03-02T18:00"))
        assertThat(RecurringRules.programmeAt(list, at("2026-03-02T18:00"))?.title).isEqualTo("News")
        assertThat(RecurringRules.programmeAt(list, at("2026-03-02T19:00"))).isNull()
    }
}
