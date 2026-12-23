/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.radio

import app.opentv.data.model.Programme
import app.opentv.radio.RadioList
import app.opentv.radio.RadioSection
import app.opentv.radio.RadioStation

/**
 * One line of the Radio page: as many stations as fit side by side. Lines rather than a grid, because
 * the remote's steps through a long list are only kept cheap for a LazyColumn (see LazyListDpad).
 */
internal class RadioRow(val section: RadioSection, val index: Int, val stations: List<RadioStation>) {
    val key: String get() = "${section.key}#$index"
    val startsSection: Boolean get() = index == 0

    /** Names one card: a favourite is on the page twice, under its category as well. */
    fun cardKey(station: RadioStation): String = "${section.key}/${station.id}"
}

internal fun radioRows(list: RadioList, columns: Int): List<RadioRow> =
    list.sections.flatMap { section ->
        section.stations.chunked(columns).mapIndexed { index, stations -> RadioRow(section, index, stations) }
    }

/**
 * What is on each station, by its id. Of the guide ids a station might go by, the first with any
 * programmes counts, as in the guide.
 */
internal fun airingOn(stations: Collection<RadioStation>, programmes: List<Programme>): Map<Long, List<Programme>> {
    val byGuideId = programmes.groupBy { it.epgChannelId }
    return buildMap {
        for (station in stations) {
            val own = station.guideIds.firstNotNullOfOrNull(byGuideId::get) ?: continue
            put(station.id, own.sortedBy { it.startUtcMillis })
        }
    }
}
