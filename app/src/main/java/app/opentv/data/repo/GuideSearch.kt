/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.shownName

/**
 * Searching the guide for a programme — "when is the match on", "is there a Columbo tonight".
 *
 * The database finds programmes whose title or description contains the words; this decides what
 * the viewer sees. Kept free of Android so the ranking is unit-tested.
 */
object GuideSearch {

    /** Programmes shown. A search that matches more than this wants more words, not more rows. */
    const val RESULT_LIMIT = 60

    /** Rows read from the database before ranking: enough that title hits are never crowded out. */
    const val SCAN_LIMIT = 600

    /** One programme and the channels it airs on, best channel first. */
    data class Hit(val programme: Programme, val channels: List<Channel>) {
        val channel: Channel get() = channels.first()
    }

    /**
     * The LIKE pattern for [query], or null when the query is too short to mean anything.
     * `%`, `_` and the escape character itself are escaped (the DAO declares `ESCAPE '\'`), so a
     * search for `100%` finds "100% Hits" rather than everything starting with 100.
     */
    fun likePattern(query: String): String? {
        val q = query.trim()
        if (q.length < 2) return null
        val escaped = buildString {
            for (c in q) {
                if (c == '\\' || c == '%' || c == '_') append('\\')
                append(c)
            }
        }
        return "%$escaped%"
    }

    /**
     * Pairs each programme with the visible channels it feeds, and orders the result.
     *
     * - The same airing listed by two guide feeds (same guide channel and start) is shown once.
     * - A programme no visible channel carries is dropped: it can be neither watched nor reminded.
     * - Quality copies of one channel (same group key) count as one channel.
     * - Title matches come before description-only matches, a title that *starts* with the words
     *   before one that merely contains them, then what is on now, then the soonest.
     */
    fun rank(
        query: String,
        programmes: List<Programme>,
        channels: List<Channel>,
        nowUtcMillis: Long,
        limit: Int = RESULT_LIMIT,
    ): List<Hit> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val byGuideId = HashMap<String, MutableList<Channel>>()
        for (channel in channels) {
            for (id in channel.epgCandidates.distinct()) byGuideId.getOrPut(id) { ArrayList() } += channel
        }
        val carriersByGuideId = byGuideId.mapValues { (_, carriers) ->
            carriers.distinctBy { it.groupKey.ifBlank { "id:${it.id}" } }
                .sortedWith(compareByDescending<Channel> { it.favourite }.thenBy { it.sortIndex }.thenBy { it.shownName })
        }
        return programmes
            .distinctBy { it.epgChannelId to it.startUtcMillis }
            .mapNotNull { programme ->
                val carriers = carriersByGuideId[programme.epgChannelId].orEmpty()
                if (carriers.isEmpty()) null else RankedHit(Hit(programme, carriers), relevance(q, programme))
            }
            .sortedWith(
                compareBy<RankedHit> { it.relevance }
                    .thenBy { if (it.hit.programme.isLiveAt(nowUtcMillis)) 0 else 1 }
                    .thenBy { it.hit.programme.startUtcMillis },
            )
            .take(limit)
            .map { it.hit }
    }

    private data class RankedHit(val hit: Hit, val relevance: Int)

    /** 0 = title starts with the words, 1 = title contains them, 2 = only the description does. */
    internal fun relevance(lowerQuery: String, programme: Programme): Int {
        val title = programme.title.lowercase()
        return when {
            title.startsWith(lowerQuery) -> 0
            title.contains(lowerQuery) -> 1
            else -> 2
        }
    }
}
