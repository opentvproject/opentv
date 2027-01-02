/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.antenna

import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.repo.EpgOffsets
import java.util.Locale

/** A delay belongs to the rebroadcast service, never to the shared XMLTV ID. */
internal object DelayedGuide {
    const val HOUR = 3_600_000L
    private val suffix = Regex("""(?i)\s*\+\s*1(?:\s+(?:HD|SD|UHD))?$""")
    private val quality = Regex("""(?i)\s+(?:HD|SD|UHD)$""")
    private fun name(s: String) = s.trim().lowercase(Locale.ROOT)
    data class Pairing(val target: TerrestrialChannel, val original: String, val sources: List<TerrestrialChannel>)

    fun pairings(stations: List<TerrestrialChannel>): List<Pairing> = stations.mapNotNull { target ->
        val label = name(target.name)
        if (!target.publishedTv || !suffix.containsMatchIn(label)) return@mapNotNull null
        val original = label.replace(suffix, "").trim()
        if (original.isEmpty() || '+' in original) return@mapNotNull null
        val family = stations.filter {
            it.publishedTv && it.input == target.input && it.network == target.network &&
                name(it.name).replace(quality, "") == original.replace(quality, "")
        }
        val matches = family.filter { name(it.name) == original }.ifEmpty { family }
        if (matches.isEmpty()) null else Pairing(target, matches.first().name, matches)
    }

    // Conflicting simulcasts, explicit target mappings and competing feeds are never guessed.
    fun source(pair: Pairing, channels: Map<String, Channel>): String? {
        if (channels[pair.target.key]?.epgOverrideId != null) return null
        return pair.sources.mapNotNull { channels[it.key]?.takeUnless { c -> c.hidden }?.epgOverrideId }
            .distinct().singleOrNull()
    }

    suspend fun supplement(
        db: OpenTvDatabase, pairs: List<Pairing>, existing: List<Programme>,
        now: Long, offsets: Map<String, Int>,
    ): List<Programme> {
        if (pairs.isEmpty()) return existing
        val channels = db.channels().forSource(ANTENNA_ID).associateBy { it.streamId }
        val feeds = db.epgFeeds().enabled()
        val end = now + 7 * 86_400_000L
        val spread = EpgOffsets.maxSpreadMillis(offsets)
        val extra = pairs.flatMap { pair ->
            val id = source(pair, channels) ?: return@flatMap emptyList()
            val rows = feeds.mapNotNull { feed ->
                db.programmes().forGuideChannels(feed.id, listOf(id), now - HOUR - spread, end + spread)
                    .takeIf { it.isNotEmpty() }
            }.singleOrNull() ?: return@flatMap emptyList()
            val targetId = "dvb:${pair.target.key}"
            val local = existing.filter { it.epgChannelId == targetId }
            EpgOffsets.shiftIntoWindow(rows, offsets, now - HOUR, end - HOUR).mapNotNull { row ->
                val start = row.startUtcMillis + HOUR
                val stop = row.endUtcMillis + HOUR
                if (local.any { it.startUtcMillis < stop && it.endUtcMillis > start }) null
                else row.copy(id = 0, feedId = ANTENNA_ID, epgChannelId = targetId,
                    startUtcMillis = start, endUtcMillis = stop, syncStamp = 0)
            }
        }
        return existing + extra
    }
}
