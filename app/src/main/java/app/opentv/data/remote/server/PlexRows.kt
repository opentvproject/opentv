/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote.server

import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.SkipKind
import app.opentv.data.model.Source
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Turns what a Plex server says about its films, shows and episodes into the app's own rows.
 *
 * A row that has no id, no name or no file to play gives null and is left out.
 */
internal class PlexRows(private val source: Source) {

    private val root = source.url.trimEnd('/')

    fun movie(row: PlexJson, libraryId: String): Movie? {
        val version = bestVersion(row) ?: return null
        return Movie(
            sourceId = source.id,
            streamId = row.text("ratingKey") ?: return null,
            name = row.text("title") ?: return null,
            categoryId = libraryId,
            posterUrl = address(row.text("thumb")),
            rating = rating(row),
            year = year(row),
            plot = row.text("summary"),
            durationSeconds = seconds(row.long("duration") ?: version.durationMillis),
            containerExtension = version.extension,
            streamUrl = version.url,
            addedMillis = millis(row.long("addedAt")),
            backdropUrl = address(row.text("art")),
            cast = names(row, "Role"),
            genre = names(row, "Genre"),
            tmdbId = outsideId(row, "tmdb", "com.plexapp.agents.themoviedb"),
            director = names(row, "Director"),
            imdbId = outsideId(row, "imdb", "com.plexapp.agents.imdb"),
        )
    }

    fun series(row: PlexJson, libraryId: String): Series? {
        return Series(
            sourceId = source.id,
            seriesId = row.text("ratingKey") ?: return null,
            name = row.text("title") ?: return null,
            categoryId = libraryId,
            posterUrl = address(row.text("thumb")),
            rating = rating(row),
            year = year(row),
            plot = row.text("summary"),
            addedMillis = millis(row.long("addedAt")),
            backdropUrl = address(row.text("art")),
            cast = names(row, "Role"),
            genre = names(row, "Genre"),
            tmdbId = outsideId(row, "tmdb", "com.plexapp.agents.themoviedb"),
            imdbId = outsideId(row, "imdb", "com.plexapp.agents.imdb"),
        )
    }

    /**
     * One episode. [page] is the list it came in: what every row of a list has in common, such as
     * the season, may be said once on the list and left off the rows.
     *
     * An episode without a number comes back with none; see [numbered].
     */
    fun episode(row: PlexJson, page: PlexJson, seriesId: String): Episode? {
        val version = bestVersion(row) ?: return null
        return Episode(
            sourceId = source.id,
            seriesId = seriesId,
            episodeId = row.text("ratingKey") ?: return null,
            // Season 0 is the specials, and stays 0.
            season = (row.int("parentIndex") ?: page.int("parentIndex"))?.takeIf { it >= 0 } ?: 1,
            episodeNumber = row.int("index")?.takeIf { it >= 0 } ?: NO_NUMBER,
            title = row.text("title").orEmpty(),
            plot = row.text("summary"),
            durationSeconds = seconds(row.long("duration") ?: version.durationMillis),
            stillUrl = address(row.text("thumb")),
            streamUrl = version.url,
        )
    }

    /** Skip times and subtitle files for one title, from its own page on the server. */
    fun playback(item: PlexJson): ServerPlayback = ServerPlayback(
        skips = item.list("Marker").mapNotNull(::skip).sortedBy { it.startMillis },
        subtitles = bestVersion(item)?.part?.list("Stream").orEmpty().mapNotNull(::subtitle),
    )

    // ---- Which file to play ----

    /** One version of a title, such as the 4K one or the one made for a phone. Plex calls it a Media. */
    private class Version(
        /** The file. When a version is split over several, the first of them. */
        val part: PlexJson,
        val url: String,
        val extension: String?,
        val durationMillis: Long?,
        /** All in one file. */
        val whole: Boolean,
        val lines: Int,
        val bitrate: Long,
    )

    /**
     * The sharpest version, and of two equally sharp ones the one with the higher bitrate. A
     * version split over several files comes last whatever its size: the app plays one file, so the
     * film would stop at the end of the first disc.
     */
    private fun bestVersion(row: PlexJson): Version? = row.list("Media").mapNotNull(::version)
        .maxWithOrNull(compareBy({ it.whole }, { it.lines }, { it.bitrate }))

    private fun version(media: PlexJson): Version? {
        val parts = media.list("Part")
        val part = parts.firstOrNull() ?: return null
        val path = part.text("key") ?: return null
        return Version(
            part = part,
            url = address(path) ?: return null,
            extension = extension(part.text("container") ?: media.text("container"), path),
            durationMillis = media.long("duration") ?: part.long("duration"),
            whole = parts.size == 1,
            lines = lines(media),
            bitrate = media.long("bitrate") ?: 0,
        )
    }

    /** What the file would be called on disk. A transport stream is the one Plex names differently. */
    private fun extension(container: String?, path: String): String? = when (container) {
        null -> path.substringAfterLast('/').substringAfterLast('.', "").ifEmpty { null }
        "mpegts" -> "ts"
        else -> container
    }

    /**
     * How sharp a version is, as a number of lines. The server's own label goes first, because it
     * puts like with like: a widescreen film of 1920 by 800 is a 1080 one, and so is a copy that
     * had a few pixels trimmed off. The size in pixels is for when there is no label.
     */
    private fun lines(media: PlexJson): Int =
        when (val label = media.text("videoResolution")?.lowercase().orEmpty()) {
            "8k" -> 4320
            "4k" -> 2160
            "sd" -> 480
            else -> label.trimEnd('p', 'i').toIntOrNull()
                ?: maxOf(media.int("height") ?: 0, (media.int("width") ?: 0) / 16 * 9)
        }

    // ---- Skip times and subtitles ----

    private fun skip(marker: PlexJson): ServerSkip? {
        val kind = when (marker.text("type")) {
            "intro" -> SkipKind.INTRO
            // Plex's documentation lists "credit" and shows "credits".
            "credits", "credit" -> SkipKind.CREDITS
            // Adverts, bookmarks and the like, which the app has no use for.
            else -> return null
        }
        val start = marker.long("startTimeOffset")?.takeIf { it >= 0 } ?: return null
        val end = marker.long("endTimeOffset")?.takeIf { it > start } ?: return null
        return ServerSkip(kind, start, end)
    }

    private fun subtitle(stream: PlexJson): ServerSubtitle? {
        if (stream.int("streamType") != SUBTITLE_STREAM) return null
        // Only a subtitle in a file of its own has an address. The player finds the others in the video.
        val key = stream.text("key") ?: return null
        val type = when (stream.text("codec")?.lowercase()) {
            "srt", "subrip" -> "application/x-subrip"
            "vtt", "webvtt" -> "text/vtt"
            "ass", "ssa" -> "text/x-ssa"
            // VobSub and PGS are pictures of text, which the player can't load on their own.
            else -> return null
        }
        // Old subtitle files come in every encoding there is. The player expects UTF-8, and the
        // server converts when asked.
        val url = address(key)?.toHttpUrlOrNull()?.newBuilder()?.setQueryParameter("encoding", "utf-8")?.build()
            ?: return null
        return ServerSubtitle(
            url = url.toString(),
            mimeType = type,
            language = stream.text("languageTag") ?: stream.text("languageCode"),
            label = stream.text("displayTitle") ?: stream.text("title") ?: stream.text("language"),
        )
    }

    // ---- Small readings ----

    /** The whole address of something on the server. Some artwork is hosted by Plex and already has one. */
    private fun address(path: String?): String? = when {
        path == null -> null
        path.startsWith("https://", ignoreCase = true) || path.startsWith("http://", ignoreCase = true) -> path
        else -> root + "/" + path.trimStart('/')
    }

    private fun rating(row: PlexJson): Double? = (row.double("audienceRating") ?: row.double("rating"))?.takeIf { it > 0 }

    private fun year(row: PlexJson): Int? =
        (row.int("year") ?: row.text("originallyAvailableAt")?.take(4)?.toIntOrNull())?.takeIf { it > 0 }

    private fun names(row: PlexJson, list: String): String? =
        row.list(list).mapNotNull { it.text("tag") }.distinct().joinToString(", ").ifEmpty { null }

    /**
     * A title's id at IMDb or TMDB. It is one of the entries in `Guid` (`imdb://tt0088763`). In a
     * library still matched by one of Plex's old agents it is inside the single `guid`, behind the
     * agent's name (`com.plexapp.agents.imdb://tt0088763?lang=en`).
     */
    private fun outsideId(row: PlexJson, site: String, oldAgent: String): String? =
        (row.list("Guid").mapNotNull { it.text("id") } + listOfNotNull(row.text("guid")))
            .firstOrNull { it.startsWith("$site://") || it.startsWith("$oldAgent://") }
            ?.substringAfter("://")?.substringBefore('?')?.substringBefore('/')?.ifEmpty { null }

    companion object {
        private const val SUBTITLE_STREAM = 3

        /** Holds the place of a number until [numbered] gives the episode a real one. */
        private const val NO_NUMBER = -1

        /**
         * Where this user left a title, or null if they never started it. That is most of a library,
         * and there is nothing to say about those.
         */
        fun watch(row: PlexJson): ServerWatch? {
            val position = row.long("viewOffset")?.coerceAtLeast(0) ?: 0
            val played = (row.long("viewCount") ?: 0) > 0
            if (position == 0L && !played) return null
            return ServerWatch(
                itemId = row.text("ratingKey") ?: return null,
                positionMillis = position,
                durationMillis = row.long("duration") ?: 0,
                played = played,
                lastPlayedMillis = millis(row.long("lastViewedAt")),
            )
        }

        /**
         * Gives every episode a number. Programmes filed by date have none, and the app both sorts
         * by number and finds the next episode by it, so two without one would be taken for the
         * same. They go after their season's last numbered episode, in the order the server has them.
         */
        fun numbered(episodes: List<Episode>): List<Episode> {
            val last = HashMap<Int, Int>()
            episodes.forEach { last[it.season] = maxOf(last[it.season] ?: 0, it.episodeNumber) }
            return episodes.map { episode ->
                val number = if (episode.episodeNumber != NO_NUMBER) {
                    episode.episodeNumber
                } else {
                    (last.getValue(episode.season) + 1).also { last[episode.season] = it }
                }
                episode.copy(episodeNumber = number, title = episode.title.ifEmpty { "Episode $number" })
            }
        }

        /** Plex counts dates in seconds. 0 when it gives none. */
        private fun millis(seconds: Long?): Long = (seconds ?: 0) * 1000

        /** And lengths in milliseconds. */
        private fun seconds(millis: Long?): Int? = millis?.let { (it / 1000).toInt() }?.takeIf { it > 0 }
    }
}
