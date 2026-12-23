/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.skip

import app.opentv.data.model.SkipKind
import app.opentv.data.model.SkipMarker

/** What a [SkipMarker]'s times are for. */
object SkipScopes {
    /** One film or episode, by the key its resume position uses. */
    fun title(mediaKey: String): String = mediaKey

    /** Every episode of one season: what the viewer marks by hand. */
    fun season(sourceId: Long, seriesId: String, season: Int): String = "season:$sourceId:$seriesId:$season"
}

/** Where a [SkipMarker] came from. */
object SkipOrigins {
    const val VIEWER = "viewer"
    const val INTRO_DB = "introdb"

    /** An online lookup that found nothing, remembered so it is not repeated every time. */
    const val NOTHING = "none"
}

/**
 * A stretch of the picture that can be jumped over.
 *
 * @param approximate times marked on another episode of the season. The intro may start a little
 * sooner or later in this one, so the button is offered early and nothing is skipped unasked before
 * the marked start.
 */
data class SkipSegment(
    val kind: SkipKind,
    val startMillis: Long,
    val endMillis: Long,
    val approximate: Boolean = false,
)

/**
 * Which stretches of a film or episode can be jumped over, and which of them is on now.
 *
 * Times can come from four places: the viewer, chapters in the file, the media server, an online
 * lookup. For each kind the first of those that has any is used whole. The viewer comes first,
 * because marking times by hand is what someone does when the others are missing or wrong.
 */
class SkipPlan(segments: List<SkipSegment>, private val durationMillis: Long) {

    val segments: List<SkipSegment> = segments
        .map { it.onTimeline(durationMillis) }
        .filter { it.startMillis >= 0 && it.endMillis - it.startMillis >= MIN_LENGTH_MILLIS }
        .filter { durationMillis <= 0 || it.startMillis < durationMillis }

    /** What a Skip button would jump over at [positionMillis], or null. End credits have no button. */
    fun offerAt(positionMillis: Long): SkipSegment? {
        val able = segments.filter { it.kind != SkipKind.CREDITS && positionMillis < it.endMillis - TAIL_MILLIS }
        return able.filter { positionMillis >= it.startMillis }.maxByOrNull { it.startMillis }
            ?: able.filter { it.approximate && positionMillis >= it.startMillis - LEAD_MILLIS }
                .minByOrNull { it.startMillis }
    }

    /**
     * The stretch to jump over without being asked, for viewers who chose that: only as it begins.
     * Someone who winds back into the middle of an intro wants to watch it.
     */
    fun startingAt(positionMillis: Long): SkipSegment? =
        offerAt(positionMillis)?.takeIf { positionMillis in it.startMillis..it.startMillis + STARTING_MILLIS }

    /** Where the end credits begin, when that is known and leaves something worth not watching. */
    val creditsStartMillis: Long? =
        this.segments.filter { it.kind == SkipKind.CREDITS }.minOfOrNull { it.startMillis }
            ?.takeIf { durationMillis > 0 && it >= durationMillis / 2 && durationMillis - it >= MIN_CREDITS_MILLIS }

    /** How far somebody has got who stops at [positionMillis]: once the end credits run, to the end. */
    fun reached(positionMillis: Long): Long =
        if (creditsStartMillis != null && positionMillis >= creditsStartMillis) maxOf(positionMillis, durationMillis) else positionMillis

    companion object {
        /** Shorter than this and the button would be gone before it could be pressed. */
        const val MIN_LENGTH_MILLIS = 5_000L

        /** How early the button appears for times marked on another episode. */
        const val LEAD_MILLIS = 15_000L

        /** The button goes just before the end: pressing it then would jump nowhere. */
        const val TAIL_MILLIS = 2_000L
        private const val STARTING_MILLIS = 3_000L
        private const val MIN_CREDITS_MILLIS = 10_000L

        val EMPTY = SkipPlan(emptyList(), 0)

        /** Takes each kind from the first of [sources] that has it. */
        fun of(durationMillis: Long, vararg sources: List<SkipSegment>): SkipPlan =
            SkipPlan(
                SkipKind.entries.flatMap { kind ->
                    sources.firstNotNullOfOrNull { found -> found.filter { it.kind == kind }.ifEmpty { null } }.orEmpty()
                },
                durationMillis,
            )

        /**
         * End credits marked by hand are kept as a distance back from the end, below zero: episodes
         * of a season differ in length, but their credits run for about as long.
         */
        private fun SkipSegment.onTimeline(durationMillis: Long): SkipSegment = when {
            startMillis >= 0 -> this
            durationMillis <= 0 -> copy(startMillis = -1, endMillis = -1)
            else -> copy(startMillis = durationMillis + startMillis, endMillis = durationMillis)
        }
    }
}

fun SkipMarker.toSegment(): SkipSegment =
    SkipSegment(kind, startMillis, endMillis, approximate = origin == SkipOrigins.VIEWER)
