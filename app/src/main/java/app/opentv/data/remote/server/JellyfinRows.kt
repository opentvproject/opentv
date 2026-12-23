/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Channel
import app.opentv.data.model.ChannelNumber
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Programme
import app.opentv.data.model.Series
import app.opentv.data.remote.server.JellyfinJson.child
import app.opentv.data.remote.server.JellyfinJson.children
import app.opentv.data.remote.server.JellyfinJson.date
import app.opentv.data.remote.server.JellyfinJson.decimal
import app.opentv.data.remote.server.JellyfinJson.flag
import app.opentv.data.remote.server.JellyfinJson.int
import app.opentv.data.remote.server.JellyfinJson.millis
import app.opentv.data.remote.server.JellyfinJson.text
import app.opentv.data.remote.server.JellyfinJson.texts
import app.opentv.sports.CategoryChoice
import kotlinx.serialization.json.JsonObject

/**
 * Turns the server's rows into the app's. Each of these gives null for a row that can't be used:
 * one with no id or no name, or one for something the server knows of but doesn't have.
 */
internal class JellyfinRows(private val server: JellyfinServer, private val sourceId: Long) {

    private val categories = CategoryChoice()

    fun movie(row: JsonObject, libraryId: String): Movie? {
        val id = row.text("Id") ?: return null
        val name = row.text("Name") ?: return null
        if (row.isMissing) return null
        val extension = fileExtension(row, id)
        return Movie(
            sourceId = sourceId,
            streamId = id,
            name = name,
            categoryId = libraryId,
            posterUrl = image(id, "Primary", row.child("ImageTags").text("Primary"), POSTER_WIDTH),
            rating = row.decimal("CommunityRating"),
            year = row.year,
            plot = row.text("Overview"),
            durationSeconds = row.seconds,
            containerExtension = extension,
            streamUrl = streamUrl(row, id, extension),
            addedMillis = row.date("DateCreated") ?: 0,
            backdropUrl = image(id, "Backdrop", row.texts("BackdropImageTags").firstOrNull(), BACKDROP_WIDTH),
            cast = row.people("Actor"),
            genre = joined(row.texts("Genres")),
            tmdbId = row.provider("Tmdb"),
            director = row.people("Director"),
            imdbId = row.provider("Imdb"),
        )
    }

    fun series(row: JsonObject, libraryId: String): Series? {
        val id = row.text("Id") ?: return null
        val name = row.text("Name") ?: return null
        if (row.isMissing) return null
        return Series(
            sourceId = sourceId,
            seriesId = id,
            name = name,
            categoryId = libraryId,
            posterUrl = image(id, "Primary", row.child("ImageTags").text("Primary"), POSTER_WIDTH),
            rating = row.decimal("CommunityRating"),
            year = row.year,
            plot = row.text("Overview"),
            addedMillis = row.date("DateCreated") ?: 0,
            backdropUrl = image(id, "Backdrop", row.texts("BackdropImageTags").firstOrNull(), BACKDROP_WIDTH),
            cast = row.people("Actor"),
            genre = joined(row.texts("Genres")),
            tmdbId = row.provider("Tmdb"),
            imdbId = row.provider("Imdb"),
        )
    }

    /** One episode. If the server has no number for it, it has none here either until [numbered]. */
    fun episode(row: JsonObject, seriesId: String): Episode? {
        val id = row.text("Id") ?: return null
        if (row.isMissing) return null
        return Episode(
            sourceId = sourceId,
            seriesId = seriesId,
            episodeId = id,
            // Season 0 is the specials, on the server as here.
            season = row.int("ParentIndexNumber") ?: 1,
            episodeNumber = row.int("IndexNumber") ?: UNNUMBERED,
            title = row.text("Name") ?: "Episode",
            plot = row.text("Overview"),
            durationSeconds = row.seconds,
            stillUrl = image(id, "Primary", row.child("ImageTags").text("Primary"), STILL_WIDTH),
            streamUrl = streamUrl(row, id, fileExtension(row, id)),
        )
    }

    /**
     * Gives every episode without a number one of its own: the next after the highest in its
     * season, in the server's order. Left alike they would look like one episode, and "next
     * episode" would skip all but the first.
     */
    fun numbered(episodes: List<Episode>): List<Episode> {
        val highest = HashMap<Int, Int>()
        for (it in episodes) highest[it.season] = maxOf(highest[it.season] ?: 0, it.episodeNumber)
        return episodes.map {
            if (it.episodeNumber != UNNUMBERED) return@map it
            val next = highest.getValue(it.season) + 1
            highest[it.season] = next
            it.copy(episodeNumber = next)
        }
    }

    /** Where the user left a film or episode, or null if they haven't started it. */
    fun watch(row: JsonObject): ServerWatch? {
        val id = row.text("Id") ?: return null
        val state = row.child("UserData") ?: return null
        val position = state.millis("PlaybackPositionTicks") ?: 0
        val played = state.flag("Played")
        if (position <= 0 && !played) return null
        return ServerWatch(
            itemId = id,
            positionMillis = position,
            durationMillis = row.millis("RunTimeTicks") ?: 0,
            played = played,
            lastPlayedMillis = state.date("LastPlayedDate") ?: 0,
        )
    }

    fun channel(row: JsonObject, index: Int): Channel? {
        val id = row.text("Id") ?: return null
        val name = row.text("Name") ?: return null
        val number = ChannelNumber.parse(row.text("ChannelNumber") ?: row.text("Number"))
        return Channel(
            sourceId = sourceId,
            streamId = id,
            name = name,
            categoryId = null,
            logoUrl = image(id, "Primary", row.child("ImageTags").text("Primary"), POSTER_WIDTH),
            epgChannelId = id,
            number = number?.major,
            numberMinor = number?.minor,
            // A real address on the server, but only of the channel's details. A channel has no
            // stream until it is opened, and then a new one each time: see JellyfinApi.liveUrl.
            streamUrl = server.url("LiveTv", "Channels", id).toString(),
            cmd = LIVE_COMMAND + id,
            sortIndex = index,
            // Emby has no channel type, only the kind of media.
            radio = row.text("ChannelType") == "Radio" || row.text("MediaType") == "Audio",
        )
    }

    fun programme(row: JsonObject, feedId: Long): Programme? {
        val channelId = row.text("ChannelId") ?: return null
        val title = row.text("Name") ?: return null
        val start = row.date("StartDate") ?: return null
        val end = row.date("EndDate")?.takeIf { it > start } ?: return null
        return Programme(
            feedId = feedId,
            epgChannelId = channelId,
            startUtcMillis = start,
            endUtcMillis = end,
            title = title,
            description = row.text("Overview") ?: row.text("EpisodeTitle"),
            // The server's own mark for sport is set for the genres its owner chose, whatever those are
            // called. A film about boxing can have it as well, and so can the news.
            category = categories.of(
                row.texts("Genres"),
                markedAsSport = row.flag("IsSports") && !row.flag("IsMovie") && !row.flag("IsNews"),
            ),
            season = row.int("ParentIndexNumber"),
            episode = row.int("IndexNumber"),
            iconUrl = row.text("Id")?.let { image(it, "Primary", row.child("ImageTags").text("Primary"), POSTER_WIDTH) },
        )
    }

    /**
     * Where the file itself is, untouched by the server. This is also what the app knows a title
     * by from one refresh and one device to the next, so nothing that changes may go in it: no
     * play session, no device id.
     */
    private fun streamUrl(row: JsonObject, id: String, extension: String?): String = server.url(
        "Videos",
        id,
        if (extension == null) "stream" else "stream.$extension",
        query = mapOf("static" to true, "mediaSourceId" to if (server.isEmby) version(id, row).text("Id") else id),
    ).toString()

    private fun fileExtension(row: JsonObject, id: String): String? =
        extension(row.text("Container") ?: version(id, row).text("Container"))

    /** A picture at a size worth downloading. The [tag] changes with the picture, so it can be kept until it does. */
    private fun image(id: String, type: String, tag: String?, width: Int): String? {
        if (tag == null) return null
        val path = if (type == "Backdrop") arrayOf("Items", id, "Images", type, "0") else arrayOf("Items", id, "Images", type)
        return server.url(*path, query = mapOf("maxWidth" to width, "tag" to tag)).toString()
    }

    private val JsonObject.isMissing: Boolean get() = text("LocationType") == "Virtual"

    private val JsonObject.seconds: Int? get() = millis("RunTimeTicks")?.div(1000)?.toInt()?.takeIf { it > 0 }

    private val JsonObject.year: Int?
        get() = (int("ProductionYear") ?: text("PremiereDate")?.take(4)?.toIntOrNull())?.takeIf { it > 1 }

    private fun JsonObject.people(job: String): String? =
        joined(children("People").filter { it.text("Type") == job }.mapNotNull { it.text("Name") }.take(MAX_CAST))

    /** The title's id on another site. The servers write `Tmdb` and `Imdb`; plugins aren't as careful. */
    private fun JsonObject.provider(site: String): String? {
        val ids = child("ProviderIds") ?: return null
        return ids.keys.firstOrNull { it.equals(site, ignoreCase = true) }?.let { ids.text(it) }
    }

    /** One line of names. The app splits it at the commas again, so a name's own comma has to go. */
    private fun joined(names: List<String>): String? =
        names.map { it.replace(",", "") }.distinct().joinToString(", ").ifEmpty { null }

    companion object {
        /** What [Channel.cmd] starts with for a channel this server has to open. */
        const val LIVE_COMMAND = "server:"

        private const val POSTER_WIDTH = 400
        private const val STILL_WIDTH = 480
        private const val BACKDROP_WIDTH = 1280
        private const val MAX_CAST = 12
        private const val UNNUMBERED = -1

        private val COMMON_CONTAINERS = setOf("mp4", "mkv", "matroska", "ts", "mpegts", "webm", "avi")
        private val PLAIN_EXTENSION = Regex("[a-z0-9]{1,8}")

        /** The version of a title that goes by the title's own id. The server may hold others beside it. */
        fun version(itemId: String, row: JsonObject?): JsonObject? {
            val versions = row.children("MediaSources")
            return versions.firstOrNull { it.text("Id") == itemId || it.text("Id") == "mediasource_$itemId" }
                ?: versions.firstOrNull()
        }

        /**
         * One file extension for a container. A server may give every name a container goes by:
         * `mov,mp4,m4a,3gp,3g2,mj2` is an mp4.
         */
        fun extension(container: String?): String? {
            val names = container?.lowercase()?.split(',')?.map { it.trim() } ?: return null
            return when (val name = names.firstOrNull { it in COMMON_CONTAINERS } ?: names.first()) {
                "matroska" -> "mkv"
                "mpegts" -> "ts"
                else -> name.takeIf(PLAIN_EXTENSION::matches)
            }
        }
    }
}
