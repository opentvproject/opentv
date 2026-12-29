/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.antenna

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import app.opentv.data.model.Programme
import app.opentv.core.ServiceLocator
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.EpgFeed
import app.opentv.data.repo.EpgOffsets
import app.opentv.data.repo.EpgRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** TV Guide owns all network requests. Only compare the selected feed's imported schedule. */
internal object StationGuide {
    data class Link(val feedId: Long, val channel: String)

    fun preferred(feeds: List<EpgFeed>, saved: Long?, country: String): EpgFeed? {
        val available = feeds.filter { it.enabled }
        return available.firstOrNull { it.id == saved }
            ?: available.firstOrNull { it.builtIn && it.name == EpgRepository.REGION_TO_FEED[country] }
            ?: available.firstOrNull { it.programmeCount > 0 }
            ?: available.firstOrNull()
    }

    data class Area(val country: String, val region: String)
    private fun city(id: String) = id.substringAfterLast('/').replace('_', ' ')
    fun regions(country: String): List<String> = if (Build.VERSION.SDK_INT >= 24 && country.isNotBlank())
        android.icu.util.TimeZone.getAvailableIDs(android.icu.util.TimeZone.SystemTimeZoneType.CANONICAL_LOCATION,
            country, null).map(::city).distinct().sorted() else emptyList()

    fun defaults(locale: Locale = android.content.res.Resources.getSystem().configuration.locale,
                 zone: String = TimeZone.getDefault().id): Area {
        val local = if (Build.VERSION.SDK_INT >= 24) runCatching {
            android.icu.util.TimeZone.getRegion(zone)
        }.getOrNull() else null
        val country = locale.country.ifEmpty { local?.takeIf { it.length == 2 }.orEmpty() }
        return Area(country, if (country.isNotBlank() && local == country) city(zone) else "")
    }

    data class Listing(val title: String, val start: Long, val end: Long)
    data class Comparison(val broadcast: Listing, val online: Listing)
    data class Suggestion(val guide: String, val name: String, val evidence: List<Comparison>, val inferred: Boolean = false)
    private fun Programme.listing() = Listing(title, startUtcMillis, endUtcMillis)
    private val separators = Regex("[^\\p{L}\\p{N}]")
    private fun normal(s: String) = s.lowercase(Locale.ROOT).replace(separators, "")

    /** Score independent titles, not repeats. Identical schedules never break a tie. */
    class Matcher(local: Map<Long, List<Programme>>, region: String, private val now: Long = System.currentTimeMillis()) {
        private val titles = local.flatMap { (id, rows) -> rows.map { id to it } }
            .groupBy { normal(it.second.title) }
        private val scores = mutableMapOf<Long, MutableMap<String, MutableMap<String, Comparison>>>()
        private val names = mutableMapOf<String, String>()
        private val area = normal(region)
        private fun inRegion(name: String) = normal(name).contains(area)
        fun channel(id: String, name: String) {
            if (name.isNotBlank() && name.length <= 120 && name.none(Char::isISOControl) &&
                id.isNotBlank() && id.length <= 200 && id.none(Char::isISOControl)) names[id] = name
        }
        // Prefer the live showing of a repeat, then the one nearest the current time.
        private fun distance(start: Long, end: Long) = maxOf(0L, start - now, now - end)

        fun programme(row: Programme) {
            if (row.epgChannelId !in names) return
            val title = normal(row.title)
            if (title.isBlank()) return
            for ((id, tv) in titles[title].orEmpty()) {
                if (abs(row.startUtcMillis - tv.startUtcMillis) <= 300_000 &&
                    abs(row.endUtcMillis - tv.endUtcMillis) <= 300_000) {
                    val matches = scores.getOrPut(id) { mutableMapOf() }
                        .getOrPut(row.epgChannelId) { mutableMapOf() }
                    val old = matches[title]?.broadcast
                    if (old == null || distance(tv.startUtcMillis, tv.endUtcMillis) < distance(old.start, old.end)) {
                        matches[title] = Comparison(tv.listing(), row.listing())
                    }
                }
            }
        }
        fun results(): Map<Long, Suggestion> = scores.mapNotNull { (id, items) ->
            val eligible = items.filterKeys { inRegion(names.getValue(it)) }
            val top = eligible.values.maxOfOrNull { it.size } ?: return@mapNotNull null
            val key = eligible.keys.singleOrNull { items.getValue(it).size == top }
            if (key == null || top < 2) return@mapNotNull null
            val evidence = items.getValue(key).values.sortedBy { distance(it.broadcast.start, it.broadcast.end) }
            id to Suggestion(key, names.getValue(key), evidence)
        }.toMap()

        // Keep ties and single-show hits for the viewer. Region only limits automatic choices.
        fun review(): Review {
            val options = scores.mapValues { (_, channels) ->
                channels.map { (key, shows) ->
                    Suggestion(key, names.getValue(key), shows.values.sortedBy {
                        distance(it.broadcast.start, it.broadcast.end)
                    })
                }.sortedWith(compareByDescending<Suggestion> { it.evidence.size }
                    .thenByDescending { inRegion(it.name) }.thenBy { it.name }.thenBy { it.guide })
            }
            return Review(results(), options, names.toMap())
        }
    }

    data class Review(
        val automatic: Map<Long, Suggestion> = emptyMap(),
        val possible: Map<Long, List<Suggestion>> = emptyMap(),
        val channels: Map<String, String> = emptyMap(),
    ) {
        fun ranked(station: TerrestrialChannel, used: Set<String>): List<Suggestion> =
            possible[station.id].orEmpty().sortedWith(compareByDescending<Suggestion> { it.evidence.size }
                .thenByDescending { normal(it.name) == normal(station.name) }
                .thenBy { it.guide in used })

        fun choices(station: TerrestrialChannel, query: String = "", used: Set<String> = emptySet()): List<Suggestion> {
            val hits = ranked(station, used)
            val ranked = hits.mapTo(hashSetOf()) { it.guide }
            val text = query.trim()
            fun accepts(name: String) = name.contains(text, ignoreCase = true)
            return hits.filter { accepts(it.name) } + channels.asSequence()
                .filter { (key, name) -> key !in ranked && accepts(name) }
                .map { (key, name) -> Suggestion(key, name, emptyList()) }
                .sortedWith(compareBy<Suggestion> { it.name.lowercase(Locale.ROOT) }.thenBy { it.guide }).toList()
        }

        // Preserve an explicit link when revisiting setup, even if today's programmes differ.
        fun initial(stations: List<TerrestrialChannel>, feed: Long): Map<Long, Suggestion> =
            stations.mapNotNull { station ->
                val link = station.guide
                val pick = if (link == null) automatic[station.id]?.takeIf { candidate ->
                    // Simulcasts must not silently claim the same guide channel twice.
                    stations.none { other -> other.id != station.id && (other.guide == Link(feed, candidate.guide) ||
                        (other.guide == null && automatic[other.id]?.guide == candidate.guide)) }
                } else {
                    if (link.feedId != feed) return@mapNotNull null
                    val name = channels[link.channel] ?: return@mapNotNull null
                    possible[station.id]?.find { it.guide == link.channel }
                        ?: Suggestion(link.channel, name, emptyList())
                }
                pick?.let { station.id to it }
            }.toMap()
    }

    suspend fun suggest(context: Context, stations: List<TerrestrialChannel>, feedId: Long, region: String) =
        withContext(Dispatchers.IO) {
            val graph = ServiceLocator.get(context)
            val now = System.currentTimeMillis()
            val local = stations.associate { it.id to Antenna.programmes(context, it, now) }
            review(graph.database, feedId, region, local, graph.settings.epgOffsets.value, now)
        }

    internal suspend fun compare(db: OpenTvDatabase, feedId: Long, region: String,
                                 local: Map<Long, List<Programme>>, offsets: Map<String, Int>,
                                 now: Long): Map<Long, Suggestion> =
        review(db, feedId, region, local, offsets, now).automatic

    internal suspend fun review(db: OpenTvDatabase, feedId: Long, region: String,
                                local: Map<Long, List<Programme>>, offsets: Map<String, Int>,
                                now: Long): Review {
        if (db.epgFeeds().byId(feedId)?.enabled != true) return Review()
        val shows = local.values.flatten()
        val matcher = Matcher(local, region, now)
        val aliases = db.epgAliases().forFeed(feedId)
        for (alias in aliases) matcher.channel(alias.epgId, alias.name)
        if (shows.isEmpty()) return matcher.review()
        val extra = EpgOffsets.maxSpreadMillis(offsets) + 300_000L
        val start = shows.minOf { it.startUtcMillis } - extra
        val end = shows.maxOf { it.startUtcMillis } + extra
        // Bound memory on big national guides and keep IDs below SQLite's parameter limit.
        for (batch in aliases.chunked(100)) {
            currentCoroutineContext().ensureActive()
            for (row in db.programmes().forGuideChannels(feedId, batch.map { it.epgId }, start, end)) {
                matcher.programme(EpgOffsets.shift(row, offsets))
            }
        }
        return matcher.review()
    }

    suspend fun listings(context: Context, link: Link): List<Listing> = withContext(Dispatchers.IO) {
        val graph = ServiceLocator.get(context)
        val offsets = graph.settings.epgOffsets.value
        val spread = EpgOffsets.maxSpreadMillis(offsets)
        val now = System.currentTimeMillis()
        val end = now + 12 * 3_600_000L
        val rows = graph.database.programmes().forGuideChannels(link.feedId, listOf(link.channel),
            now - spread, end + spread)
        EpgOffsets.shiftIntoWindow(rows, offsets, now, end).sortedBy { it.startUtcMillis }.take(2).map { it.listing() }
    }

    /** Build the same antenna timeline from the current shared feed. Never reuse Room primary
     * keys from the source feed or merge a same-named XMLTV ID from a different provider. */
    suspend fun supplement(db: OpenTvDatabase, stations: List<TerrestrialChannel>, local: List<Programme>,
                           now: Long, offsets: Map<String, Int>): List<Programme> {
        val links = stations.mapNotNull { it.guide }.distinct()
        if (links.isEmpty()) return local
        val guides = mutableMapOf<Link, List<Programme>>()
        val spread = EpgOffsets.maxSpreadMillis(offsets)
        val end = now + 7 * 86_400_000L
        for ((feedId, group) in links.groupBy { it.feedId }) {
            for (batch in group.chunked(100)) {
                val rows = db.programmes().forGuideChannels(feedId, batch.map { it.channel }, now - spread, end + spread)
                val shifted = EpgOffsets.shiftIntoWindow(rows, offsets, now, end)
                guides.putAll(shifted.groupBy { Link(feedId, it.epgChannelId) })
            }
        }
        return merge(stations, local, guides, now)
    }

    internal fun merge(stations: List<TerrestrialChannel>, local: List<Programme>,
                       guides: Map<Link, List<Programme>>, now: Long): List<Programme> {
        val broadcast = local.groupBy { it.epgChannelId }
        return local + stations.flatMap { station ->
            val id = "dvb:${station.key}"
            val current = broadcast[id].orEmpty()
            guides[station.guide].orEmpty().filter { p ->
                p.endUtcMillis > now && current.none { it.startUtcMillis < p.endUtcMillis && p.startUtcMillis < it.endUtcMillis }
            }.map { it.copy(id = 0, feedId = ANTENNA_ID, epgChannelId = id, syncStamp = 0) }
        }
    }
}
