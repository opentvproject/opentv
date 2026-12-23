/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import android.util.Log
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.server.JellyfinJson.fields
import app.opentv.data.remote.server.JellyfinJson.int
import app.opentv.data.remote.server.JellyfinJson.list
import app.opentv.data.remote.server.JellyfinJson.text
import java.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl

/**
 * Reads a server's lists, however long they are: films, shows, episodes, channels and the guide.
 *
 * Each list has a function here that gives its address, asking only for what the app keeps, and
 * [readAll] fetches it. In the addresses, `page` is which part of the list to send.
 */
internal class JellyfinLists(private val web: JellyfinHttp) {

    /**
     * Reads a list to its end, a page at a time. Each row is turned into something smaller with
     * [read] as it comes, so a big library's JSON is never in memory all at once. A row that
     * [read] has no use for is skipped.
     *
     * The server's own count doesn't decide when to stop. Too low and titles would go missing; too
     * high and this would never end. The last page is one that is empty, or brings nothing new
     * (from a server that ignores where it was asked to start), or is short with no more promised.
     */
    suspend fun <T : Any> readAll(
        server: JellyfinServer,
        url: (page: Map<String, Any?>) -> HttpUrl,
        pageSize: Int = if (server.isEmby) EMBY_PAGE else PAGE,
        read: (row: JsonObject, index: Int) -> T?,
    ): List<T> {
        val all = ArrayList<T>()
        val seen = HashSet<String>()
        var start = 0
        var skipped = 0
        while (true) {
            val page = web.get(server, url(mapOf("startIndex" to start, "limit" to pageSize)))
            val rows = rows(server, page)
            var fresh = 0
            for (row in rows.map { it.fields }) {
                val id = row.text("Id")
                if (row == null || id == null) {
                    skipped++
                    continue
                }
                if (!seen.add(id)) continue
                fresh++
                val made = read(row, all.size)
                if (made == null) skipped++ else all += made
            }
            start += rows.size
            val promised = page.fields.int("TotalRecordCount") ?: 0
            if (fresh == 0 || (rows.size < pageSize && start >= promised)) break
        }
        if (skipped > 0) Log.w("JellyfinApi", "Skipped $skipped row(s) that can't be used, kept ${all.size}")
        return all
    }

    /** The rows of an answer. One with no list in it is a fault, and must not pass for an empty library. */
    fun rows(server: JellyfinServer, answer: JsonElement): List<JsonElement> = answer.fields.list("Items")
        ?: throw JellyfinException("${server.name} sent an answer this app doesn't understand.")

    /** Whether a library has any films, or any shows. */
    suspend fun holds(server: JellyfinServer, libraryId: String, kind: StreamKind): Boolean =
        rows(server, web.get(server, titles(server, libraryId, kind, mapOf("limit" to 1)))).isNotEmpty()

    /** One library's films or shows. */
    fun titles(server: JellyfinServer, libraryId: String, kind: StreamKind, page: Map<String, Any?>): HttpUrl {
        val isFilm = kind == StreamKind.MOVIE
        val fields = "Overview,Genres,People,ProviderIds,DateCreated"
        val query = mapOf(
            "parentId" to libraryId,
            "includeItemTypes" to if (isFilm) "Movie" else "Series",
            "recursive" to true,
            "fields" to when {
                !server.isEmby -> fields
                isFilm -> "$fields,$EMBY_TITLE,$EMBY_FILE"
                else -> "$fields,$EMBY_TITLE"
            },
            "enableImageTypes" to "Primary,Backdrop",
            "imageTypeLimit" to 1,
            // Or a film in a collection would be hidden behind the collection.
            (if (server.isEmby) "groupItemsIntoCollections" else "collapseBoxSetItems") to false,
            // Two films can have the same name. The second key keeps them in the same order from
            // one page to the next.
            "sortBy" to "SortName,DateCreated",
            "sortOrder" to "Ascending",
        ) + page
        return if (server.isEmby) server.url("Users", server.userId.orEmpty(), "Items", query = query)
        else server.url("Items", query = query + ("userId" to server.userId))
    }

    fun episodes(server: JellyfinServer, seriesId: String, page: Map<String, Any?>): HttpUrl = server.url(
        "Shows", seriesId, "Episodes",
        query = mapOf(
            "userId" to server.userId,
            "fields" to if (server.isEmby) "Overview,IndexNumber,$EMBY_FILE" else "Overview",
            // A server can list the episodes it doesn't have as well. Emby doesn't document how to
            // ask it not to, so the rows themselves are looked at too, in JellyfinRows.
            "isMissing" to if (server.isEmby) null else false,
            "enableImageTypes" to "Primary",
            "imageTypeLimit" to 1,
        ) + page,
    )

    /** The episodes the user left part-way, the latest first. [at] is where this server keeps that list. */
    fun started(server: JellyfinServer, at: HttpUrl): HttpUrl = server.with(
        at,
        mapOf(
            "userId" to server.userId,
            "includeItemTypes" to "Episode",
            // Emby lists nothing here that is inside a folder unless told to look there.
            "recursive" to if (server.isEmby) true else null,
            "limit" to IN_PROGRESS,
            "enableImages" to false,
        ),
    )

    /** For every show that was begun, the episode that comes next. */
    fun nextUp(server: JellyfinServer): HttpUrl = server.url(
        "Shows", "NextUp",
        query = mapOf("userId" to server.userId, "limit" to IN_PROGRESS, "enableImages" to false),
    )

    fun channels(server: JellyfinServer, page: Map<String, Any?>): HttpUrl = server.url(
        "LiveTv", "Channels",
        query = mapOf(
            "userId" to server.userId,
            "fields" to if (server.isEmby) "ChannelNumber" else null,
            "enableImageTypes" to "Primary",
            "imageTypeLimit" to 1,
            "enableUserData" to false,
            "addCurrentProgram" to false,
        ) + page,
    )

    /** Everything on air at any time between [fromUtcMillis] and [toUtcMillis], so also what has started by then. */
    fun guide(server: JellyfinServer, fromUtcMillis: Long, toUtcMillis: Long, page: Map<String, Any?>): HttpUrl = server.url(
        "LiveTv", "Programs",
        query = mapOf(
            "userId" to server.userId,
            "minEndDate" to Instant.ofEpochMilli(fromUtcMillis),
            "maxStartDate" to Instant.ofEpochMilli(toUtcMillis),
            "fields" to if (server.isEmby) "Overview,Genres,StartDate,EndDate,IndexNumber" else "Overview,Genres",
            "enableImageTypes" to "Primary",
            "imageTypeLimit" to 1,
            "enableUserData" to false,
            "sortBy" to "StartDate,Name",
            "sortOrder" to "Ascending",
        ) + page,
    )

    companion object {
        /** Rows of the guide to ask for at a time. They are small, and a week of them is a great many. */
        const val GUIDE_PAGE = 1000

        /** As many shows as anyone is really in the middle of. */
        private const val IN_PROGRESS = 30

        /** The same for everything else. Emby's rows are big: they have the details of every file in them. */
        private const val PAGE = 500
        private const val EMBY_PAGE = 200

        /** What Emby leaves out unless asked. Jellyfin always sends these. */
        private const val EMBY_TITLE = "ProductionYear,PremiereDate,CommunityRating"

        /** The same, for something with a file. Emby gives the file an id of its own, which its address needs. */
        private const val EMBY_FILE = "Container,RunTimeTicks,MediaSources,UserDataLastPlayedDate"
    }
}
