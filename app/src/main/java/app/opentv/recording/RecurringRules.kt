/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import app.opentv.core.ReusedRegex
import app.opentv.data.model.Programme
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.SeriesRule
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

/**
 * What a recurring rule records: which guide entries a series link matches, which of its recordings are of
 * which airing, and when a time slot falls. Pure, so the matching can be tested without a database or a clock.
 */
object RecurringRules {

    /** Every day of the week, as a [SeriesRule.slotDays] mask. */
    const val EVERY_DAY = 0b111_1111

    fun dayBit(day: DayOfWeek): Int = 1 shl (day.value - 1)

    /**
     * The loose key a series link matches titles by: case and punctuation ignored, and the
     * decoration guides put round a title ("New: Countryfile", "Countryfile (R)", "Live: Match of
     * the Day") taken off, so the first-run and the repeat are the same series.
     */
    fun titleKey(title: String): String {
        var t = title.trim().lowercase()
        PREFIXES.forEach { prefix -> if (t.startsWith(prefix)) t = t.removePrefix(prefix).trimStart() }
        t = SUFFIX.replace(t, "")
        // Letters and digits of any script: a Cyrillic or Arabic title is not an empty key.
        return NON_LETTER_OR_DIGIT.replace(t, "")
    }

    /**
     * The key rules were made with before: ASCII letters and digits only, decoration kept. Still
     * honoured for those rules — except the empty key it gave a title in another script, which
     * would match every such title on the channel.
     */
    fun legacyTitleKey(title: String): String = NON_ASCII_ALNUM.replace(title.lowercase(), "")

    /** True when [programme] is an airing of series link [rule]. A slot rule matches no titles. */
    fun matchesTitle(rule: SeriesRule, programme: Programme): Boolean {
        if (rule.isSlot || rule.titleKey.isEmpty()) return false
        return titleKey(programme.title) == rule.titleKey || legacyTitleKey(programme.title) == rule.titleKey
    }

    /**
     * [programmes] with each airing in them once. Guides differ by a few minutes, and one has two episodes
     * where another has a long one: what shares more than half of its time with an earlier one is the same.
     */
    fun once(programmes: List<Programme>): List<Programme> = programmes.fold(emptyList()) { kept, next ->
        val known = kept.any { one ->
            val shared = minOf(one.endUtcMillis, next.endUtcMillis) - maxOf(one.startUtcMillis, next.startUtcMillis)
            shared * 2 > minOf(one.lengthMillis, next.lengthMillis)
        }
        if (known) kept else kept + next
    }

    private val Programme.lengthMillis get() = endUtcMillis - startUtcMillis

    /** How much longer than its programme a recording is, as the viewer wants it, before and after. */
    data class Padding(val earlyMillis: Long, val lateMillis: Long) {
        /**
         * When the programme that [recording] was made for begins. A booking is for a little earlier. One that
         * was made while its programme was on already is not, and nothing tells which of the two it was.
         */
        private fun beginnings(recording: Recording): List<Long> = listOfNotNull(
            recording.scheduledStartMillis + earlyMillis,
            recording.scheduledStartMillis.takeIf { recording.status != RecordingStatus.SCHEDULED },
        )

        /** Whether [recording] has just the time that one of [airing] has to have. */
        fun fits(recording: Recording, airing: Programme): Boolean = airing.startUtcMillis in beginnings(recording)

        /** Whether [recording] begins and ends about when one of [airing] would. */
        fun nearly(recording: Recording, airing: Programme): Boolean {
            val near = airing.lengthMillis / 2
            return beginnings(recording).any { abs(it - airing.startUtcMillis) < near } &&
                abs(recording.scheduledEndMillis - lateMillis - airing.endUtcMillis) < near
        }
    }

    /**
     * Those of a rule's recordings ([made]) that are of [airing]: at its time, or at one nearby where the
     * guide has nothing any more, because it had [airing] there until now. Where that isn't clear, it is
     * none of [airing]'s: an episode that is recorded twice is better than one that isn't.
     */
    fun recordingsOf(airing: Programme, airings: List<Programme>, made: List<Recording>, padding: Padding): List<Recording> =
        made.filter { recording ->
            padding.fits(recording, airing) || padding.nearly(recording, airing) && airings.none { padding.fits(recording, it) }
        }

    /** One time a slot rule records. */
    data class Occurrence(val startMillis: Long, val endMillis: Long)

    /**
     * Every time slot [rule] falls between [fromMillis] and [untilMillis] in [zone], oldest first,
     * including one already under way at [fromMillis]. Local wall-clock time: "18:00 every day"
     * is 18:00 on both sides of a clock change, and a time the clock skips moves to just after it.
     */
    fun occurrences(rule: SeriesRule, fromMillis: Long, untilMillis: Long, zone: ZoneId): List<Occurrence> {
        val startMinute = rule.slotStartMinute ?: return emptyList()
        val durationMillis = rule.slotDurationMinutes * 60_000L
        if (durationMillis <= 0 || rule.slotDays and EVERY_DAY == 0 || untilMillis <= fromMillis) return emptyList()
        val time = LocalTime.of((startMinute / 60).coerceIn(0, 23), startMinute % 60)
        // From the day before, so a slot that started yesterday evening and is still on is found.
        var date = Instant.ofEpochMilli(fromMillis - durationMillis).atZone(zone).toLocalDate()
        val lastDate = Instant.ofEpochMilli(untilMillis).atZone(zone).toLocalDate()
        val out = mutableListOf<Occurrence>()
        while (!date.isAfter(lastDate)) {
            if (rule.slotDays and dayBit(date.dayOfWeek) != 0) {
                val start = ZonedDateTime.of(date, time, zone).toInstant().toEpochMilli()
                val end = start + durationMillis
                if (end > fromMillis && start < untilMillis) out += Occurrence(start, end)
            }
            date = date.plusDays(1)
        }
        return out
    }

    /** The slot for "this programme's time, every day" (or every week on its day, with [weekly]). */
    data class Slot(val startMinute: Int, val durationMinutes: Int, val days: Int)

    fun slotFor(programme: Programme, zone: ZoneId, weekly: Boolean): Slot {
        val start = Instant.ofEpochMilli(programme.startUtcMillis).atZone(zone)
        val minutes = ((programme.endUtcMillis - programme.startUtcMillis) / 60_000L).toInt().coerceAtLeast(1)
        return Slot(
            startMinute = start.hour * 60 + start.minute,
            durationMinutes = minutes,
            days = if (weekly) dayBit(start.dayOfWeek) else EVERY_DAY,
        )
    }

    /** The guide entry on at [atMillis], to name a slot recording after; null when the guide is silent. */
    fun programmeAt(programmes: List<Programme>, atMillis: Long): Programme? =
        programmes.firstOrNull { atMillis >= it.startUtcMillis && atMillis < it.endUtcMillis }

    private val PREFIXES = listOf("new:", "new -", "live:", "live -")
    private val SUFFIX = ReusedRegex("""\s*\((r|repeat|new)\)\s*$""")
    private val NON_ASCII_ALNUM = ReusedRegex("[^a-z0-9]")
    private val NON_LETTER_OR_DIGIT = ReusedRegex("""[^\p{L}\p{N}]""")
}
