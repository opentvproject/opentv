/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.antenna

import androidx.room.withTransaction
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.Programme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** Name proposals for published TV services only. The viewer reviews them before saving. */
internal object TunerGuideNames {
    private val punctuation = Regex("[^\\p{L}\\p{N}+]+")
    private val quality = Regex("(?i)(?:uhd|fhd|hd|sd)$")
    private val channelNumber = Regex("^channel(?=[0-9]+$)")
    private fun compact(name: String) = name.lowercase(Locale.ROOT).replace(punctuation, "")

    private fun base(name: String): String {
        val raw = name.trim().lowercase(Locale.ROOT)
        val clean = if (raw.endsWith(" hd") || raw.endsWith(" sd") || name.trim().endsWith("HD") ||
            name.trim().endsWith("SD")) raw.replace(quality, "") else raw
        return compact(clean).replace(channelNumber, "")
    }

    private fun local(name: String, region: String): String? {
        val text = name.trim()
        if (region.isBlank() || !text.endsWith(" $region", ignoreCase = true)) return null
        return base(text.dropLast(region.length).trim())
    }

    // Keep different cities separate. A bare national listing is a fallback only
    // when no local variant exists. Never infer a station from an LCN alone.
    fun propose(stations: List<TerrestrialChannel>, aliases: List<EpgChannelAlias>, region: String): StationGuide.Review {
        val names = aliases.associate { it.epgId to it.name }
        val plain = mutableMapOf<String, MutableSet<String>>()
        val regional = mutableMapOf<String, MutableSet<String>>()
        for (entry in aliases) for (name in entry.names) {
            plain.getOrPut(base(name)) { mutableSetOf() }.add(entry.epgId)
            local(name, region)?.let { regional.getOrPut(it) { mutableSetOf() }.add(entry.epgId) }
        }
        val picks = mutableMapOf<Long, StationGuide.Suggestion>()
        val options = mutableMapOf<Long, List<StationGuide.Suggestion>>()
        for (station in stations) {
            if (!station.publishedTv || station.name.isBlank()) continue
            val key = local(station.name, region) ?: base(station.name)
            if (key.isBlank() || '+' in key) continue
            val keys = listOf(key, key.removeSuffix("tv")).distinct().filter { it.length >= 3 || it == key }
            val hits = keys.firstNotNullOfOrNull { regional[it] ?: plain[it] }.orEmpty()
            if (hits.isEmpty()) continue
            val choices = hits.map { StationGuide.Suggestion(it, names.getValue(it), emptyList()) }
            options[station.id] = choices
            // Published SD/HD simulcasts can deliberately share one schedule.
            choices.singleOrNull()?.let { picks[station.id] = it }
        }
        return StationGuide.Review(picks, options, names)
    }

    private val firstService = Regex("""^([\p{L}]{2,})\s+(?:one|1)$""", RegexOption.IGNORE_CASE)
    private val brandWithGenre = Regex("""^([\p{L}\p{N}]+)\s+([\p{L}]{3,})$""")

    // The fallback only proposes candidates for the same market. No guide IDs, LCN
    // assignments, stored answers or provider-specific rename tables are used.
    internal fun infer(
        direct: StationGuide.Review, stations: List<TerrestrialChannel>, region: String,
        shows: Map<String, List<Programme>>,
    ): StationGuide.Review {
        val picks = direct.automatic.toMutableMap()
        val options = direct.possible.toMutableMap()
        val localIds = direct.channels.mapNotNull { (id, name) ->
            local(name, region)?.let { id to it }
        }.toMap()
        fun suggest(station: TerrestrialChannel, id: String) {
            val match = StationGuide.Suggestion(id, direct.channels.getValue(id), emptyList(), inferred = true)
            picks[station.id] = match
            options[station.id] = listOf(match)
        }
        fun schedule(id: String) = shows[id].orEmpty().sortedBy { it.startUtcMillis }
            .map { Triple(it.startUtcMillis, it.endUtcMillis, it.title) }

        val tv = stations.filter { it.publishedTv && '+' !in it.name }
        for (station in tv.filter { '/' in it.name && it.id !in options }) {
            // For a shared channel, all parts must resolve and have the same timeline.
            val parts = station.name.split('/').map { base(it) }
            if (parts.any { it.isEmpty() }) continue
            val ids = parts.mapNotNull { part -> localIds.keys.singleOrNull { localIds[it] == part } }
            if (ids.size != parts.size) continue
            val timeline = schedule(ids.first())
            if (timeline.size >= 3 && ids.drop(1).all { schedule(it) == timeline }) suggest(station, ids.first())
        }

        for (group in tv.groupBy { Triple(it.input, it.network, it.transport) }.values) {
            if (group.first().transport <= 0) continue
            val byName = group.groupBy { local(it.name, region) ?: base(it.name) }
            val used = group.mapNotNull { picks[it.id]?.guide }.toMutableSet()
            // A primary service labelled "One" and a numbered companion are
            // candidates only in a complete, well anchored family on this multiplex.
            for (station in group.filter { it.id !in options }) {
                val label = station.name.trim().replace(quality, "").trim()
                val root = firstService.matchEntire(label)?.groupValues?.get(1)?.let(::compact) ?: continue
                val main = localIds.keys.singleOrNull { localIds[it] == root } ?: continue
                if (root in byName || main in used) continue
                val second = root + "2"
                val family = byName.filterKeys { it.startsWith(root) }
                val guides = localIds.filterValues { it.startsWith(root) }
                if (second !in family || family.size < 4 || family.size != guides.size) continue
                val primary = base(station.name)
                if (primary !in family || family.getValue(primary).any { it.id in options }) continue
                val anchors = family.filterKeys { it != primary && it != second }
                if (anchors.values.any { siblings -> siblings.any { picks[it.id]?.guide !in guides } }) continue
                if (family.getValue(second).any { it.id in options }) continue
                val remaining = (guides.keys - used - main).singleOrNull() ?: continue
                family.getValue(primary).forEach { suggest(it, main) }
                family.getValue(second).forEach { suggest(it, remaining) }
                used.addAll(listOf(main, remaining))
            }
            // Compare the actual category mix, not titles containing the word.
            // A winner must have enough samples, a substantial share and a clear lead.
            val votes = mutableMapOf<String, MutableList<TerrestrialChannel>>()
            for (station in group.filter { it.id !in options }) {
                val match = brandWithGenre.matchEntire(station.name.trim()) ?: continue
                val root = compact(match.groupValues[1])
                val genre = compact(match.groupValues[2])
                val main = byName[root]?.firstOrNull()?.let { picks[it.id]?.guide } ?: continue
                if (localIds[main] != root) continue
                val family = localIds.filterValues { it.startsWith(root) && it != root &&
                    it[root.length].isLetter() }.keys - used
                if (family.size < 2) continue
                val scores = family.mapNotNull { id ->
                    val rows = shows[id].orEmpty()
                    if (rows.size < 12) return@mapNotNull null
                    val hits = rows.count { compact(it.category.orEmpty()) == genre }
                    id to (hits.toDouble() / rows.size)
                }.sortedByDescending { it.second }
                if (scores.size != family.size) continue
                val (winner, share) = scores.first()
                if (share >= 0.25 && share >= 2 * scores[1].second) {
                    votes.getOrPut(winner) { mutableListOf() }.add(station)
                }
            }
            for ((winner, voters) in votes) {
                if (voters.map { base(it.name) }.distinct().size == 1) voters.forEach { suggest(it, winner) }
            }
        }
        return direct.copy(automatic = picks, possible = options)
    }

    suspend fun review(
        db: OpenTvDatabase, stations: List<TerrestrialChannel>, feed: Long, region: String,
        lineup: List<TerrestrialChannel> = stations,
    ): StationGuide.Review = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        val populated = db.programmes().upcomingGuideIds(feed, now).toSet()
        val direct = propose(lineup, db.epgAliases().forFeed(feed).filter { it.epgId in populated }, region)
        val requested = stations.mapTo(hashSetOf()) { it.id }
        val missing = stations.filter { it.id !in direct.possible && '+' !in it.name }
        val prefixes = missing.flatMap { station ->
            station.name.split('/').map { compact(it.trim().substringBefore(' ')) }.filter { it.isNotEmpty() }
        }.toSet()
        val ids = direct.channels.filterValues { name ->
            val key = local(name, region)
            key != null && prefixes.any { key.startsWith(it) }
        }.keys
        val shows = if (ids.size in 1..80) {
            db.programmes().forGuideChannels(feed, ids.toList(), now, now + 3 * 86_400_000L).groupBy { it.epgChannelId }
        } else emptyMap()
        val result = infer(direct, lineup, region, shows)
        result.copy(automatic = result.automatic.filterKeys { it in requested },
            possible = result.possible.filterKeys { it in requested })
    }

    // Use the normal per-channel guide selection. Preserve tuner labels, numbers,
    // manual selections and the broadcast-only choices of other inputs.
    suspend fun save(db: OpenTvDatabase, selected: List<TerrestrialChannel>) = db.withTransaction {
        val links = selected.map { requireNotNull(it.guide) }
        val feed = links.map { it.feedId }.distinct().single()
        check(db.epgFeeds().byId(feed)?.enabled == true)
        val populated = db.programmes().upcomingGuideIds(feed, System.currentTimeMillis()).toSet()
        val channels = db.channels().forSource(ANTENNA_ID).associateBy { it.streamId }
        for (station in selected) {
            val channel = channels.getValue(station.key)
            val guide = requireNotNull(station.guide).channel
            check(station.publishedTv && channel.streamUrl == station.uri.toString() &&
                channel.name == station.name && !channel.hidden && channel.epgOverrideId == null && guide in populated)
            db.channels().setEpgOverride(channel.id, guide)
        }
    }
}
